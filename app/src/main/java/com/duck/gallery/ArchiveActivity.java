package com.duck.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

/** File manager for the whole phone: categories, folders, storage analysis, recent files and a recycle bin. */
public class ArchiveActivity extends Activity {
    static final File ROOT = Util.ROOT;
    private static final int PICK = 7;
    private static final int HOME = 0, FOLDER = 1, CATEGORY = 2, ANALYSIS = 3, TRASH = 4, RECENT = 5, APPS = 6, FAV = 7, SEARCH = 8;
    static final int IMG = 0, AUD = 1, VID = 2, DOC = 3, APP = 4, OTH = 5;
    private static final String[] CAT_NAMES = {"Imágenes", "Audio", "Videos", "Documentos", "Aplicaciones", "Archivos"};
    static final int[] CAT_ICONS = {R.drawable.ic_photos, R.drawable.ic_audio, R.drawable.ic_video,
            R.drawable.ic_note, R.drawable.ic_android, R.drawable.ic_file};
    static final int[] CAT_COLORS = {0xFF8E44C8, 0xFF1F9E8F, 0xFFE0434B, 0xFF2F7DE1, 0xFF7CB342, 0xFF8E8E93};
    private static final int GREY = 0xFF999999;

    // ---- Whole-storage scan (shared, so coming back is instant) ----

    private static final class Entry {
        File f;
        long size, time;
    }

    private static final class Scan {
        final List<List<Entry>> cat = new ArrayList<>();
        final long[] size = new long[6];
        final int[] count = new int[6];
        final List<Entry> recent = new ArrayList<>();
        long dlSize, recentSize, trashSize;
        int dlCount, trashCount, appCount, recentCount;
        PriorityQueue<Entry> big = new PriorityQueue<>(32, (a, b) -> Long.compare(a.size, b.size));
        Scan() { for (int i = 0; i < 6; i++) cat.add(new ArrayList<>()); }
    }

    private static final class AppItem {
        String label, pkg, version;
        long size;
        android.graphics.drawable.Drawable icon;
        String apk;
        boolean system;
    }

    private static volatile List<AppItem> appList;
    private static boolean loadingApps, showSystem;

    private static volatile Scan last;
    private static volatile long scanAt;
    private static boolean scanning;

    static int classify(String name) {
        int dot = name.lastIndexOf('.');
        String e = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        switch (e) {
            case "jpg": case "jpeg": case "png": case "webp": case "gif": case "bmp": case "heic": case "heif": return IMG;
            case "mp3": case "m4a": case "aac": case "wav": case "flac": case "ogg": case "opus": case "amr": return AUD;
            case "mp4": case "mkv": case "webm": case "3gp": case "mov": case "avi": return VID;
            case "pdf": case "doc": case "docx": case "xls": case "xlsx": case "ppt": case "pptx": case "odt":
            case "ods": case "txt": case "rtf": case "csv": case "epub": case "md": return DOC;
            case "apk": case "apks": case "xapk": return APP;
            default: return OTH;
        }
    }

    private static void add(Scan s, File f, long size, long time, long weekAgo, String download) {
        Entry e = new Entry();
        e.f = f;
        e.size = size;
        e.time = time;
        int c = classify(f.getName());
        s.size[c] += size;
        s.count[c]++;
        if (c != OTH || s.cat.get(c).size() < 20000) s.cat.get(c).add(e);
        if (f.getPath().startsWith(download)) { s.dlSize += size; s.dlCount++; }
        if (time > weekAgo) {
            s.recentCount++;
            s.recentSize += size;
            if (s.recent.size() < 5000) s.recent.add(e); // enough to browse; keeps memory low
        }
        if (s.big.size() < 30) s.big.add(e);
        else if (size > s.big.peek().size) { s.big.poll(); s.big.add(e); }
    }

    /** One pass over the whole storage; java.nio gives size and date with a single stat per file. */
    private static void walk(Scan s, long weekAgo, String download, String skipA, String skipB) throws IOException {
        final java.nio.file.Path root = ROOT.toPath();
        java.nio.file.Files.walkFileTree(root, java.util.EnumSet.noneOf(java.nio.file.FileVisitOption.class), 14,
                new java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
            @Override public java.nio.file.FileVisitResult preVisitDirectory(java.nio.file.Path d,
                    java.nio.file.attribute.BasicFileAttributes a) {
                if (d.equals(root)) return java.nio.file.FileVisitResult.CONTINUE;
                String p = d.toString();
                if (d.getFileName().toString().startsWith(".") || p.equals(skipA) || p.equals(skipB))
                    return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override public java.nio.file.FileVisitResult visitFile(java.nio.file.Path p,
                    java.nio.file.attribute.BasicFileAttributes a) {
                String name = p.getFileName().toString();
                if (name.startsWith(".") || !a.isRegularFile()) return java.nio.file.FileVisitResult.CONTINUE;
                add(s, p.toFile(), a.size(), a.lastModifiedTime().toMillis(), weekAgo, download);
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override public java.nio.file.FileVisitResult visitFileFailed(java.nio.file.Path p, IOException e) {
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
    }

    // ---- State ----

    private int screen = HOME, cat;
    private File dir = ROOT;
    private String query = "";
    private boolean selecting;
    private final List<Object> items = new ArrayList<>();
    private final Set<File> picked = new LinkedHashSet<>();
    /** Opened by another screen (Bluetooth) to choose files: tap files to mark them, folders open, "Agregar" returns the paths. */
    private boolean pickMode;
    private FrameLayout stage, busy;
    private ListView list;
    private BaseAdapter adapter;
    private LinearLayout bar, tabs;
    private TextView empty;
    private View header;

    private static final class Holder {
        LinearLayout line;
        ImageView icon;
        TextView name, detail, check;
        int lineBg, iconBg;
    }

    @Override protected void onCreate(Bundle state) {
        Look.apply(this);
        super.onCreate(state);
        pickMode = getIntent().getBooleanExtra("pick", false);
        if (pickMode) selecting = true;
        if (state != null) {
            screen = state.getInt("screen", HOME);
            cat = state.getInt("cat");
            if (state.getString("dir") != null) {
                File d = new File(state.getString("dir"));
                if (d.isDirectory()) dir = d;
            }
        }
        stage = new FrameLayout(this);
        stage.setFitsSystemWindows(true);
        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(96));
        list.setScrollingCacheEnabled(false);
        list.setAnimationCacheEnabled(false);
        adapter = new BaseAdapter() {
            public int getCount() { return items.size() + 1; }
            public Object getItem(int i) { return i; }
            public long getItemId(int i) { return i; }
            @Override public int getViewTypeCount() { return 2; }
            @Override public int getItemViewType(int i) {
                return i > 0 && (items.get(i - 1) instanceof File || items.get(i - 1) instanceof Entry) ? 1 : IGNORE_ITEM_VIEW_TYPE;
            }
            public View getView(int i, View old, ViewGroup parent) {
                if (i == 0) {
                    if (header == null) header = headerView();
                    return header;
                }
                Object o = items.get(i - 1);
                if (o instanceof View) return (View) o;
                if (o instanceof AppItem) return appRow((AppItem) o);
                if (o instanceof String) {
                    TextView t = Ui.text(ArchiveActivity.this, (String) o, 14, GREY, Gravity.START);
                    t.setPadding(dp(22), dp(18), dp(22), dp(6));
                    return t;
                }
                if (o instanceof Entry) return row(old, ((Entry) o).f, ((Entry) o).size, ((Entry) o).time);
                return row(old, (File) o, -1, -1);
            }
        };
        list.setAdapter(adapter);
        stage.addView(list, -1, -1);
        empty = Ui.text(this, "", 15, GREY, Gravity.CENTER);
        empty.setPadding(dp(40), dp(220), dp(40), 0);
        stage.addView(empty, new FrameLayout.LayoutParams(-1, -1));

        bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.setBackground(Ui.round(this, Look.bar(), 36));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, dp(68), Gravity.BOTTOM);
        lp.setMargins(dp(12), 0, dp(12), dp(10));
        stage.addView(bar, lp);

        tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.VERTICAL);
        tabs.setBackgroundColor(Look.background());
        stage.addView(tabs, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        busy = new FrameLayout(this);
        busy.setBackgroundColor(0x99000000);
        busy.setClickable(true);
        busy.addView(new ProgressBar(this), new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));
        busy.setVisibility(View.GONE);
        stage.addView(busy, -1, -1);
        setContentView(stage);
        String openDir = state == null ? getIntent().getStringExtra("open") : null;
        if (openDir != null && new File(openDir).isDirectory()) { screen = FOLDER; dir = new File(openDir); }
        reload();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("screen", screen);
        out.putInt("cat", cat);
        out.putString("dir", dir.getPath());
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (current == this) current = null;
    }

    @Override protected void onResume() {
        super.onResume();
        current = this;
        volAt = 0;
        startScan(false);
        if (screen == APPS) appList = null; // an app may have been installed or removed meanwhile
        if (adapter != null) reload();
    }

    private int dp(float v) { return Ui.dp(this, v); }

    /** USB drives and SD cards that are plugged in right now. */
    private List<File> volCache;
    private long volAt;

    private List<File> volumes() {
        if (volCache != null && System.currentTimeMillis() - volAt < 4000) return volCache;
        List<File> out = new ArrayList<>();
        volCache = out;
        volAt = System.currentTimeMillis();
        try {
            File[] mine = getExternalFilesDirs(null);
            if (mine != null) for (File d : mine) {
                if (d == null) continue;
                String p = d.getAbsolutePath();
                int i = p.indexOf("/Android/data/");
                if (i > 0) {
                    File r = new File(p.substring(0, i));
                    if (!r.equals(ROOT) && r.isDirectory() && !out.contains(r)) out.add(r);
                }
            }
            File[] all = new File("/storage").listFiles(); // USB drives show up here too
            if (all != null) for (File f : all) {
                String n = f.getName();
                if (n.equals("emulated") || n.equals("self") || !f.isDirectory() || !f.canRead() || out.contains(f)) continue;
                out.add(f);
            }
        } catch (RuntimeException ignored) { }
        return out;
    }

    private boolean isRoot(File d) { return d.equals(ROOT) || volumes().contains(d); }

    private String volumeName(File root) {
        try {
            android.os.storage.StorageVolume v = ((android.os.storage.StorageManager) getSystemService(STORAGE_SERVICE)).getStorageVolume(root);
            if (v != null && v.getDescription(this) != null) return v.getDescription(this);
        } catch (RuntimeException ignored) { }
        return "Memoria externa";
    }

    /** The drive a file lives on. */
    private File volumeOf(File f) {
        for (File v : volumes()) if (f.getPath().startsWith(v.getPath() + "/") || f.equals(v)) return v;
        return ROOT;
    }

    /** {total, free} of the phone's own storage. The system reports the real size of the chip (e.g. 128 GB), not just the user partition. */
    private long[] storage() {
        try {
            android.app.usage.StorageStatsManager ss = (android.app.usage.StorageStatsManager) getSystemService(STORAGE_STATS_SERVICE);
            long t = ss.getTotalBytes(android.os.storage.StorageManager.UUID_DEFAULT);
            long f = ss.getFreeBytes(android.os.storage.StorageManager.UUID_DEFAULT);
            if (t > 0 && f >= 0 && f <= t) return new long[]{t, f};
        } catch (IOException | RuntimeException ignored) { }
        StatFs fs = new StatFs(ROOT.getPath());
        return new long[]{fs.getTotalBytes(), fs.getAvailableBytes()};
    }

    private View storageCard() {
        long[] st = storage();
        long used = st[0] - st[1];
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(4), dp(20), dp(12));
        box.addView(Ui.text(this, size(used) + " usados de " + size(st[0]), 18, Look.text(), Gravity.START));
        TextView sub = Ui.text(this, size(st[1]) + " libres  ·  " + Math.round(100f * used / Math.max(1, st[0])) + "% ocupado",
                13, GREY, Gravity.START);
        sub.setPadding(0, dp(2), 0, dp(10));
        box.addView(sub);
        LinearLayout meter = new LinearLayout(this);
        meter.setBackground(Ui.round(this, Look.card(), 8));
        meter.setClipToOutline(true);
        View fill = new View(this);
        fill.setBackgroundColor(Ui.BLUE);
        meter.addView(fill, new LinearLayout.LayoutParams(0, -1, (float) Math.max(used, 1)));
        meter.addView(new View(this), new LinearLayout.LayoutParams(0, -1, (float) Math.max(st[1], 1)));
        box.addView(meter, new LinearLayout.LayoutParams(-1, dp(14)));
        return box;
    }

    private boolean hasAccess() {
        return Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager();
    }

    private static ArchiveActivity current;
    private static volatile long walkAt;

    private static void scanDone() {
        ArchiveActivity a = current;
        if (a != null) a.runOnUiThread(() -> { if (!a.isDestroyed() && !a.selecting) a.reload(); });
    }

    /** The phone's media index knows every file already, so the first numbers appear in a moment. */
    private Scan indexScan(long weekAgo, String download, String skipA, String skipB) {
        Scan s = new Scan();
        String prefix = ROOT.getPath() + "/";
        try (Cursor c = getContentResolver().query(android.provider.MediaStore.Files.getContentUri("external"),
                new String[]{"_data", "_size", "date_modified"}, "_size > 0 AND format != 12289", null, null)) {
            if (c == null) return null;
            while (c.moveToNext()) {
                String p = c.getString(0);
                if (p == null || !p.startsWith(prefix) || p.contains("/.") || p.startsWith(skipA) || p.startsWith(skipB)) continue;
                add(s, new File(p), c.getLong(1), c.getLong(2) * 1000L, weekAgo, download);
            }
        } catch (RuntimeException e) {
            return null;
        }
        return s;
    }

    private void publish(Scan s) {
        Comparator<Entry> newest = (x, y) -> Long.compare(y.time, x.time);
        for (List<Entry> l : s.cat) l.sort(newest);
        s.recent.sort(newest);
        File[] tf = Store.TRASH.listFiles();
        if (tf != null) for (File f : tf) { s.trashSize += f.length(); s.trashCount++; }
        try {
            for (android.content.pm.ApplicationInfo ai : getPackageManager().getInstalledApplications(0))
                if ((ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0) s.appCount++;
        } catch (RuntimeException ignored) { }
        last = s;
        scanAt = System.currentTimeMillis();
        scanDone();
    }

    private void startScan(boolean force) {
        synchronized (ArchiveActivity.class) {
            if (scanning || !hasAccess()) return;
            if (!force && last != null && System.currentTimeMillis() - scanAt < 120_000) return;
            scanning = true;
        }
        new Thread(() -> {
            try {
                long week = System.currentTimeMillis() - 7L * 86400_000L;
                String download = new File(ROOT, "Download").getPath() + "/";
                String skipA = new File(ROOT, "Android/data").getPath(), skipB = new File(ROOT, "Android/obb").getPath();
                // after a change the index may lag behind, so only a real walk is exact
                Scan quick = force ? null : indexScan(week, download, skipA, skipB);
                boolean fast = quick != null && quick.size[0] + quick.size[1] + quick.size[2] + quick.size[3] + quick.size[4] > 0;
                if (fast) publish(quick);
                if (!fast || force) { // the heavy full walk only when the index is not enough
                    Thread.currentThread().setPriority(Thread.NORM_PRIORITY - 1);
                    Scan w = new Scan();
                    walk(w, week, download, skipA, skipB);
                    walkAt = System.currentTimeMillis();
                    publish(w);
                }
            } catch (Throwable ignored) {
                // whatever is on screen stays; the next visit tries again
            } finally {
                synchronized (ArchiveActivity.class) { scanning = false; }
                scanDone();
            }
        }, "archive-scan").start();
    }

    private static void invalidate() { scanAt = 0; }

    /** Reads the installed apps off the main thread (labels and icons are slow to load). */
    private void loadApps() {
        synchronized (ArchiveActivity.class) {
            if (loadingApps) return;
            loadingApps = true;
        }
        new Thread(() -> {
            List<AppItem> out = new ArrayList<>();
            try {
                android.content.pm.PackageManager pm = getPackageManager();
                for (android.content.pm.ApplicationInfo ai : pm.getInstalledApplications(0)) {
                    AppItem a = new AppItem();
                    a.pkg = ai.packageName;
                    a.label = String.valueOf(ai.loadLabel(pm));
                    a.icon = ai.loadIcon(pm);
                    a.apk = ai.sourceDir;
                    a.size = ai.sourceDir == null ? 0 : new File(ai.sourceDir).length();
                    a.system = (ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                            && (ai.flags & android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
                    try { a.version = pm.getPackageInfo(a.pkg, 0).versionName; } catch (Exception e) { a.version = null; }
                    out.add(a);
                }
            } catch (RuntimeException ignored) { }
            out.sort((x, y) -> x.label.compareToIgnoreCase(y.label));
            appList = out;
            synchronized (ArchiveActivity.class) { loadingApps = false; }
            runOnUiThread(() -> { if (!isDestroyed() && screen == APPS && !selecting) reload(); });
        }, "archive-apps").start();
    }

    private View appRow(AppItem a) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(16), dp(10), dp(16), dp(10));
        line.setBackground(Ui.round(this, Look.card(), 18));
        ImageView i = new ImageView(this);
        i.setImageDrawable(a.icon);
        line.addView(i, dp(44), dp(44));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(16), 0, dp(8), 0);
        TextView name = Ui.text(this, a.label, 16, Look.text(), Gravity.START);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(name);
        TextView d = Ui.text(this, (a.version == null ? "" : a.version + "  ·  ") + size(a.size)
                + (a.system ? "  ·  Sistema" : ""), 13, GREY, Gravity.START);
        d.setMaxLines(1);
        words.addView(d);
        line.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        line.setOnClickListener(v -> appDialog(a));
        FrameLayout outer = new FrameLayout(this);
        outer.setPadding(dp(12), dp(4), dp(12), dp(4));
        outer.addView(line, -1, -2);
        return outer;
    }

    private void appDialog(AppItem a) {
        new Ui.Menu(this).title(a.label)
                .add("Abrir", R.drawable.ic_android, () -> {
                    Intent l = getPackageManager().getLaunchIntentForPackage(a.pkg);
                    try {
                        if (l == null) Util.toast(this, "Esta app no se puede abrir");
                        else startActivity(l);
                    } catch (RuntimeException e) { Util.toast(this, "No se pudo abrir"); }
                })
                .add("Información de la app", R.drawable.ic_info, () -> {
                    try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.pkg))); }
                    catch (RuntimeException e) { Util.toast(this, "No se pudo abrir"); }
                })
                .add("Extraer APK con otro nombre", R.drawable.ic_download, () -> extractApk(a))
                .add("Guardar APK en otra carpeta…", R.drawable.ic_download, () -> saveApkAs(a))
                .line()
                .add("Desinstalar", R.drawable.ic_trash, () -> {
                    try { startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg))); }
                    catch (RuntimeException e) { Util.toast(this, "No se puede desinstalar"); }
                }).show();
    }

    /** Copies the app's APK to Download/Apps under a name the person picks. */
    private void extractApk(AppItem a) {
        String suggestion = (a.label + (a.version == null ? "" : "_" + a.version)).replaceAll("[\\\\/:*?\"<>|]", "_");
        Util.ask(this, "Extraer APK", "Se guarda en Descargas/Apps", "Nombre del archivo", "Guardar", suggestion, s -> {
            File dest = new File(ROOT, "Download/Apps");
            dest.mkdirs();
            File out = Util.unique(dest, s.replace('/', '_') + ".apk");
            busy.setVisibility(View.VISIBLE);
            new Thread(() -> {
                boolean ok = false;
                String why = "";
                try (InputStream in = new FileInputStream(a.apk); OutputStream o = new FileOutputStream(out)) {
                    byte[] buf = new byte[1 << 16];
                    for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
                    ok = true;
                } catch (IOException | RuntimeException e) {
                    out.delete();
                    why = String.valueOf(e.getMessage());
                }
                final boolean good = ok;
                final String reason = why;
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    busy.setVisibility(View.GONE);
                    if (!good) {
                        new Dlg(this).setTitle("No se pudo guardar en Descargas").setMessage(reason + "\n\n¿Quieres elegir tú la carpeta donde guardarlo?")
                                .setPositiveButton("ELEGIR CARPETA", (d, w) -> saveApkAs(a)).setNegativeButton("CANCELAR", null).show();
                        return;
                    }
                    Util.toast(this, "Guardado en Descargas/Apps");
                    invalidate();
                    startScan(true);
                });
            }).start();
        });
    }

    private AppItem apkToSave;
    private static final int SAVE_APK = 3902;

    /** Lets the person choose where the APK goes (works even when the Download folder is closed to the app). */
    private void saveApkAs(AppItem a) {
        apkToSave = a;
        try {
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/vnd.android.package-archive")
                    .putExtra(Intent.EXTRA_TITLE, (a.label + (a.version == null ? "" : "_" + a.version)).replaceAll("[\\\\/:*?\"<>|]", "_") + ".apk"), SAVE_APK);
        } catch (RuntimeException e) {
            Util.toast(this, "No se pudo abrir el selector de carpetas");
        }
    }

    private void writeApk(Uri to) {
        final AppItem a = apkToSave;
        if (a == null || a.apk == null) return;
        busy.setVisibility(View.VISIBLE);
        new Thread(() -> {
            String err = null;
            try (InputStream in = new FileInputStream(a.apk); OutputStream o = getContentResolver().openOutputStream(to)) {
                byte[] buf = new byte[1 << 16];
                for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
            } catch (IOException | RuntimeException e) {
                err = String.valueOf(e.getMessage());
            }
            final String bad = err;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                busy.setVisibility(View.GONE);
                Util.toast(this, bad == null ? "APK guardado" : "No se pudo guardar: " + bad);
            });
        }).start();
    }

    // ---- Content ----

    private String title() {
        switch (screen) {
            case FOLDER: return dir.equals(ROOT) ? "Almacenamiento" : isRoot(dir) ? volumeName(dir) : dir.getName();
            case CATEGORY: return CAT_NAMES[cat];
            case ANALYSIS: return "Análisis de almacenamiento";
            case TRASH: return "Papelera de reciclaje";
            case RECENT: return "Nuevos archivos";
            case APPS: return "Aplicaciones";
            case FAV: return "Favoritos";
            case SEARCH: return "Buscar";
            default: return "Archivador";
        }
    }

    private void reload() {
        items.clear();
        String q = query.toLowerCase(Locale.ROOT);
        String emptyText = "";
        Scan s = last;
        switch (screen) {
            case HOME: buildHome(s); break;
            case FOLDER: {
                if (!dir.isDirectory()) dir = ROOT;
                if (dir.equals(ROOT) && q.isEmpty()) items.add(storageCard());
                File[] all = dir.listFiles();
                List<File> folders = new ArrayList<>(), files = new ArrayList<>();
                if (all != null) for (File f : all) {
                    if (f.getName().startsWith(".")) continue;
                    if (!q.isEmpty() && !f.getName().toLowerCase(Locale.ROOT).contains(q)) continue;
                    (f.isDirectory() ? folders : files).add(f);
                }
                Comparator<File> order = sorter();
                folders.sort(order);
                files.sort(order);
                items.addAll(folders);
                items.addAll(files);
                emptyText = !q.isEmpty() ? "Nada coincide con la búsqueda"
                        : "Esta carpeta está vacía.\nToca + para importar archivos o crear una carpeta.";
                break;
            }
            case CATEGORY:
            case RECENT: {
                List<Entry> src = s == null ? null : screen == RECENT ? s.recent : s.cat.get(cat);
                if (src == null) { emptyText = "Analizando archivos…"; break; }
                if (q.isEmpty()) items.addAll(src);
                else for (Entry e : src)
                    if (e.f.getName().toLowerCase(Locale.ROOT).contains(q)) items.add(e);
                emptyText = q.isEmpty() ? "No hay archivos aquí" : "Nada coincide con la búsqueda";
                break;
            }
            case FAV: {
                List<File> files = new ArrayList<>();
                for (String path : favorites()) {
                    File f = new File(path);
                    if (!q.isEmpty() && !f.getName().toLowerCase(Locale.ROOT).contains(q)) continue;
                    files.add(f);
                }
                files.sort(sorter());
                items.addAll(files);
                emptyText = "Aún no tienes favoritos.\nSelecciona archivos y usa Más › Favorito.";
                break;
            }
            case SEARCH: {
                if (q.isEmpty()) { emptyText = "Escribe algo para buscar en todo el teléfono"; break; }
                if (s == null) { emptyText = "Analizando archivos…"; break; }
                int shown = 0;
                for (List<Entry> l : s.cat) for (Entry e : l) {
                    if (shown >= 500) break;
                    if (e.f.getName().toLowerCase(Locale.ROOT).contains(q)) { items.add(e); shown++; }
                }
                emptyText = "Nada coincide con la búsqueda";
                break;
            }
            case ANALYSIS: buildAnalysis(s); break;
            case APPS: {
                List<AppItem> apps = appList;
                if (apps == null) { loadApps(); emptyText = "Cargando aplicaciones…"; break; }
                List<AppItem> shown = new ArrayList<>();
                for (AppItem a : apps) {
                    if (a.system && !showSystem) continue;
                    if (!q.isEmpty() && !a.label.toLowerCase(Locale.ROOT).contains(q)) continue;
                    shown.add(a);
                }
                items.add("Apps instaladas (" + shown.size() + ")" + (showSystem ? "" : " · sin las del sistema"));
                items.addAll(shown);
                if (s != null) {
                    List<Entry> apks = new ArrayList<>();
                    for (Entry e : s.cat.get(APP)) {
                        if (!e.f.exists()) continue;
                        if (!q.isEmpty() && !e.f.getName().toLowerCase(Locale.ROOT).contains(q)) continue;
                        apks.add(e);
                    }
                    apks.sort((x, y) -> Long.compare(y.time, x.time));
                    if (!apks.isEmpty()) {
                        items.add("Archivos APK (" + apks.size() + ")");
                        items.addAll(apks);
                    }
                }
                break;
            }
            case TRASH: {
                File[] all = Store.TRASH.listFiles();
                List<File> files = new ArrayList<>();
                if (all != null) for (File f : all) {
                    if (!q.isEmpty() && !f.getName().toLowerCase(Locale.ROOT).contains(q)) continue;
                    files.add(f);
                }
                files.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                items.addAll(files);
                emptyText = "La papelera está vacía";
                break;
            }
        }
        picked.removeIf(f -> !f.exists());
        header = null;
        empty.setText(screen == HOME || screen == ANALYSIS || !items.isEmpty() ? "" : emptyText);
        buttons();
        buildTabs();
        adapter.notifyDataSetChanged();
    }

    private String size(long n) { return Formatter.formatFileSize(this, n); }

    private String detail(int c) {
        Scan s = last;
        return s == null ? "Calculando…" : size(s.size[c]) + " (" + s.count[c] + ")";
    }

    private void buildHome(Scan s) {
        if (!hasAccess()) {
            TextView t = Ui.pill(this, "Permitir acceso a todos los archivos", () -> {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName()));
                try { startActivity(i); } catch (RuntimeException e) { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
            });
            LinearLayout w = new LinearLayout(this);
            w.setGravity(Gravity.CENTER);
            w.setPadding(dp(16), dp(8), dp(16), dp(16));
            w.addView(t);
            items.add(w);
        }
        long[] st = storage();
        long total = st[0], used = total - st[1];
        int[] cats = {IMG, AUD, VID, APP, OTH, DOC};
        String[] names = {"Imágenes", "Audio", "Videos", "Aplicaciones", "Archivos", "Documentos"};
        for (int i = 0; i < 6; i += 3) {
            LinearLayout row = new LinearLayout(this);
            row.setPadding(dp(10), dp(5), dp(10), dp(5));
            for (int j = 0; j < 3; j++) {
                final int c = cats[i + j];
                String n = s == null ? "…" : String.valueOf(c == APP ? s.appCount : s.count[c]);
                View t = bigTile(CAT_ICONS[c], CAT_COLORS[c], names[i + j], n,
                        () -> { if (c == APP) go(APPS, ROOT, 0); else go(CATEGORY, ROOT, c); });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(118), 1);
                lp.setMargins(dp(5), 0, dp(5), 0);
                row.addView(t, lp);
            }
            items.add(row);
        }

        LinearLayout quick = new LinearLayout(this);
        quick.setPadding(dp(14), dp(14), dp(14), dp(12));
        quick.setBackground(Ui.round(this, Look.card(), 26));
        quick.addView(smallTile(R.drawable.ic_heart, 0xFFEF5A6F, "Favoritos", String.valueOf(favorites().size()), () -> go(FAV, ROOT, 0)), new LinearLayout.LayoutParams(0, -2, 1));
        quick.addView(smallTile(R.drawable.ic_download, 0xFFF0A93B, "Descargas", s == null ? "…" : String.valueOf(s.dlCount), () -> {
            File d = new File(ROOT, "Download");
            d.mkdirs();
            go(FOLDER, d, 0);
        }), new LinearLayout.LayoutParams(0, -2, 1));
        quick.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 2));
        items.add(card(quick, 6));

        LinearLayout places = new LinearLayout(this);
        places.setOrientation(LinearLayout.VERTICAL);
        places.setPadding(dp(8), dp(8), dp(8), dp(8));
        places.addView(placeRow(R.drawable.ic_storage, 0xFF9E9E9E, "Teléfono",
                "libre: " + size(st[1]) + " / total: " + size(total), () -> go(FOLDER, ROOT, 0)));
        for (File v : volumes()) {
            String detail;
            try {
                StatFs vs = new StatFs(v.getPath());
                detail = "libre: " + size(vs.getAvailableBytes()) + " / total: " + size(vs.getTotalBytes());
            } catch (RuntimeException e) { detail = "No disponible"; }
            places.addView(placeRow(R.drawable.ic_storage, 0xFF43A047, volumeName(v), detail, () -> go(FOLDER, v, 0)));
        }
        places.addView(placeRow(R.drawable.ic_lock, 0xFF3F51B5, "Privacidad",
                null, () -> startActivity(new Intent(this, VaultActivity.class))));
        items.add(card(places, 6));
    }

    private Set<String> favorites() {
        Set<String> out = new HashSet<>();
        for (String p : Store.favorites()) if (new File(p).exists()) out.add(p);
        return out;
    }

    private View card(View inner, int vertical) {
        FrameLayout w = new FrameLayout(this);
        w.setPadding(dp(10), dp(vertical), dp(10), dp(vertical));
        w.addView(inner, -1, -2);
        if (inner.getBackground() == null) inner.setBackground(Ui.round(this, Look.card(), 26));
        return w;
    }

    private void fit(TextView t) {
        t.setMaxLines(1);
        t.setAutoSizeTextTypeUniformWithConfiguration(10, 17, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    }

    /** Category tile: name and count on top, a colored glyph in the bottom corner. */
    private View bigTile(int icon, int color, String name, String count, Runnable run) {
        FrameLayout t = new FrameLayout(this);
        t.setBackground(Ui.round(this, Look.card(), 24));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(12), dp(12), dp(8), 0);
        TextView n = Ui.text(this, name, 15, Look.text(), Gravity.START);
        n.setTypeface(Look.bold());
        fit(n);
        words.addView(n, new LinearLayout.LayoutParams(-1, dp(22)));
        words.addView(Ui.text(this, count, 13, GREY, Gravity.START));
        t.addView(words, -1, -2);
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(Color.WHITE);
        i.setPadding(dp(10), dp(10), dp(10), dp(10));
        i.setBackground(Ui.round(this, color, 16));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.BOTTOM | Gravity.END);
        lp.setMargins(0, 0, dp(14), dp(12));
        t.addView(i, lp);
        t.setOnClickListener(v -> run.run());
        return t;
    }

    private View smallTile(int icon, int color, String name, String count, Runnable run) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setPadding(dp(4), dp(2), dp(4), dp(2));
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(color);
        t.addView(i, dp(40), dp(40));
        TextView n = Ui.text(this, name, 14, Look.text(), Gravity.CENTER);
        n.setPadding(0, dp(4), 0, 0);
        fit(n);
        t.addView(n, new LinearLayout.LayoutParams(-1, dp(26)));
        t.addView(Ui.text(this, count, 13, GREY, Gravity.CENTER));
        t.setOnClickListener(v -> run.run());
        return t;
    }

    private View placeRow(int icon, int color, String name, String detail, Runnable run) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(14), dp(14), dp(14), dp(14));
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(color);
        r.addView(i, dp(36), dp(36));
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setPadding(dp(18), 0, 0, 0);
        TextView n = Ui.text(this, name, 18, Look.text(), Gravity.START);
        n.setTypeface(Look.bold());
        w.addView(n);
        if (detail != null) w.addView(Ui.text(this, detail, 14, GREY, Gravity.START));
        r.addView(w, new LinearLayout.LayoutParams(0, -2, 1));
        r.setOnClickListener(v -> run.run());
        return r;
    }

    /** Header of the home screen: title, refresh, menu and a search bar. */
    private View homeHeader() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(12), dp(40), dp(12), dp(8));
        top.addView(Ui.icon(this, R.drawable.ic_menu, this::drawer), dp(52), dp(52));
        TextView t = Ui.text(this, "Categoría", 38, Look.text(), Gravity.START);
        t.setPadding(dp(8), 0, 0, 0);
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(Ui.icon(this, R.drawable.ic_restore, () -> {
            startScan(true);
            Util.toast(this, "Actualizando…");
        }), dp(52), dp(52));
        top.addView(Ui.icon(this, R.drawable.ic_settings, this::homeMenu), dp(52), dp(52));
        box.addView(top);
        LinearLayout search = new LinearLayout(this);
        search.setGravity(Gravity.CENTER_VERTICAL);
        search.setPadding(dp(18), 0, dp(18), 0);
        search.setBackground(Ui.round(this, Look.card(), 28));
        ImageView mag = new ImageView(this);
        mag.setImageResource(R.drawable.ic_search);
        mag.setColorFilter(GREY);
        search.addView(mag, dp(26), dp(26));
        search.addView(Ui.text(this, "Buscar", 17, GREY, Gravity.START), new LinearLayout.LayoutParams(-2, -2));
        ((LinearLayout.LayoutParams) search.getChildAt(1).getLayoutParams()).leftMargin = dp(10);
        search.setOnClickListener(v -> Util.ask(this, "Buscar", "", q -> { query = q; go(SEARCH, ROOT, 0); query = q; reload(); }));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, dp(56));
        sp.setMargins(dp(16), dp(6), dp(16), dp(10));
        box.addView(search, sp);
        return box;
    }

    private final SideDrawer drawer = new SideDrawer(this);

    private void drawer() {
        drawer.open("Archivador", d -> {
            d.entry(R.drawable.ic_folder, "Categorías", screen == HOME, () -> go(HOME, ROOT, 0));
            d.entry(R.drawable.ic_recent, "Recientes", screen == RECENT, () -> go(RECENT, ROOT, 0));
            d.entry(R.drawable.ic_heart, "Favoritos", screen == FAV, () -> go(FAV, ROOT, 0));
            d.entry(R.drawable.ic_storage, "Almacenamiento interno", screen == FOLDER, () -> go(FOLDER, ROOT, 0));
            d.section("Tipos de archivo");
            for (int c = 0; c < CAT_NAMES.length; c++) {
                final int cc = c;
                d.entry(CAT_ICONS[c], CAT_NAMES[c], (screen == CATEGORY && cat == c) || (c == APP && screen == APPS),
                        () -> { if (cc == APP) go(APPS, ROOT, 0); else go(CATEGORY, ROOT, cc); });
            }
            d.section("Herramientas");
            d.entry(R.drawable.ic_search, "Buscar archivos", false, () -> Util.ask(this, "Buscar", "", q -> { query = q; go(SEARCH, ROOT, 0); query = q; reload(); }));
            d.entry(R.drawable.ic_usage, "Análisis de almacenamiento", screen == ANALYSIS, () -> go(ANALYSIS, ROOT, 0));
            d.entry(R.drawable.ic_trash, "Papelera de reciclaje", screen == TRASH, () -> go(TRASH, ROOT, 0));
            d.entry(R.drawable.ic_restore, "Actualizar lista", false, () -> { startScan(true); Util.toast(this, "Actualizando…"); });
        });
    }

    private void homeMenu() {
        new Ui.Menu(this)
                .add("Papelera de reciclaje", R.drawable.ic_trash, () -> go(TRASH, ROOT, 0))
                .add("Análisis de almacenamiento", R.drawable.ic_usage, () -> go(ANALYSIS, ROOT, 0))
                .add("Aplicaciones", R.drawable.ic_android, () -> go(APPS, ROOT, 0))
                .show();
    }

    /** Bottom strip of the home screen: storage meter and the Categoría / Reciente tabs. */
    private void buildTabs() {
        tabs.removeAllViews();
        boolean show = (screen == HOME || screen == RECENT) && !selecting && bar.getVisibility() != View.VISIBLE;
        tabs.setVisibility(show ? View.VISIBLE : View.GONE);
        list.setPadding(0, 0, 0, dp(show ? (screen == HOME ? 170 : 90) : 96));
        if (!show) return;
        if (screen == HOME) {
            long[] st = storage();
            long used = st[0] - st[1];
            LinearLayout meter = new LinearLayout(this);
            meter.setBackground(Ui.round(this, Look.card(), 8));
            meter.setClipToOutline(true);
            View fill = new View(this);
            fill.setBackgroundColor(Ui.BLUE);
            meter.addView(fill, new LinearLayout.LayoutParams(0, -1, (float) Math.max(used, 1)));
            meter.addView(new View(this), new LinearLayout.LayoutParams(0, -1, (float) Math.max(st[1], 1)));
            LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-1, dp(8));
            ml.setMargins(dp(20), dp(8), dp(20), dp(6));
            tabs.addView(meter, ml);
            LinearLayout line = new LinearLayout(this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(dp(20), 0, dp(20), dp(4));
            line.addView(Ui.text(this, "Usado " + size(used) + " / total " + size(st[0]), 14, GREY, Gravity.START),
                    new LinearLayout.LayoutParams(0, -2, 1));
            TextView more = Ui.text(this, "DETALLES", 14, Ui.BLUE, Gravity.END);
            more.setTypeface(Look.bold());
            more.setPadding(dp(8), dp(8), 0, dp(8));
            more.setOnClickListener(v -> go(ANALYSIS, ROOT, 0));
            line.addView(more);
            tabs.addView(line);
        }
        LinearLayout row = new LinearLayout(this);
        row.addView(tab("Categoría", R.drawable.ic_folder, screen == HOME, () -> go(HOME, ROOT, 0)), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(tab("Reciente", R.drawable.ic_recent, screen == RECENT, () -> go(RECENT, ROOT, 0)), new LinearLayout.LayoutParams(0, -2, 1));
        tabs.addView(row);
    }

    private View tab(String name, int icon, boolean on, Runnable run) {
        TextView t = Ui.text(this, name, 14, on ? Ui.BLUE : GREY, Gravity.CENTER);
        t.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        t.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(on ? Ui.BLUE : GREY));
        t.setPadding(0, dp(8), 0, dp(10));
        t.setOnClickListener(v -> { if (!on) run.run(); });
        return t;
    }

    private String appsDetail() {
        int n = 0;
        try {
            for (android.content.pm.ApplicationInfo ai : getPackageManager().getInstalledApplications(0))
                if ((ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0) n++;
        } catch (RuntimeException ignored) { }
        return n + " apps";
    }

    private View tile(int icon, int color, String name, String detail, Runnable run) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setPadding(dp(4), dp(8), dp(4), dp(8));
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(color);
        i.setPadding(dp(18), dp(18), dp(18), dp(18));
        i.setBackground(Ui.round(this, Look.card(), 20));
        t.addView(i, dp(68), dp(68));
        TextView n = Ui.text(this, name, 14, Look.text(), Gravity.CENTER);
        n.setMaxLines(1);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        n.setPadding(0, dp(6), 0, 0);
        t.addView(n, -1, -2);
        TextView d = Ui.text(this, detail, 11, GREY, Gravity.CENTER);
        d.setMaxLines(1);
        d.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.addView(d, -1, -2);
        t.setOnClickListener(v -> run.run());
        return t;
    }

    private void go(int to, File d, int c) {
        screen = to;
        dir = d;
        cat = c;
        query = "";
        selecting = false;
        picked.clear();
        reload();
        list.setSelection(0);
    }

    private void buildAnalysis(Scan s) {
        long[] st = storage();
        long total = st[0], free = st[1], used = total - free;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(4), dp(20), dp(8));
        box.addView(Ui.text(this, size(used) + " usados de " + size(total), 18, Look.text(), Gravity.START));
        TextView sub = Ui.text(this, size(free) + " libres", 13, GREY, Gravity.START);
        sub.setPadding(0, dp(2), 0, dp(10));
        box.addView(sub);
        LinearLayout meter = new LinearLayout(this);
        meter.setBackground(Ui.round(this, Look.card(), 8));
        long known = 0;
        if (s != null) for (int c = 0; c < 6; c++) {
            known += s.size[c];
            if (s.size[c] > 0) {
                View seg = new View(this);
                seg.setBackgroundColor(CAT_COLORS[c]);
                meter.addView(seg, new LinearLayout.LayoutParams(0, -1, (float) s.size[c]));
            }
        }
        long rest = Math.max(0, used - known);
        if (rest > 0) {
            View seg = new View(this);
            seg.setBackgroundColor(0xFF55555A);
            meter.addView(seg, new LinearLayout.LayoutParams(0, -1, (float) rest));
        }
        View gap = new View(this);
        meter.addView(gap, new LinearLayout.LayoutParams(0, -1, (float) Math.max(free, 1)));
        meter.setClipToOutline(true);
        box.addView(meter, new LinearLayout.LayoutParams(-1, dp(14)));
        items.add(box);
        if (s == null) {
            items.add("Analizando archivos…");
            return;
        }
        for (int c = 0; c < 6; c++) {
            final int cc = c;
            LinearLayout line = new LinearLayout(this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(dp(22), dp(12), dp(22), dp(12));
            View dot = new View(this);
            dot.setBackground(Ui.round(this, CAT_COLORS[c], 6));
            line.addView(dot, dp(12), dp(12));
            TextView name = Ui.text(this, CAT_NAMES[c], 16, Look.text(), Gravity.START);
            name.setPadding(dp(14), 0, 0, 0);
            line.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            line.addView(Ui.text(this, size(s.size[c]) + "  (" + s.count[c] + ")", 14, GREY, Gravity.END));
            line.setOnClickListener(v -> { if (cc == APP) go(APPS, ROOT, 0); else go(CATEGORY, ROOT, cc); });
            items.add(line);
        }
        if (rest > 0) {
            LinearLayout line = new LinearLayout(this);
            line.setPadding(dp(22), dp(12), dp(22), dp(12));
            View dot = new View(this);
            dot.setBackground(Ui.round(this, 0xFF55555A, 6));
            line.addView(dot, dp(12), dp(12));
            TextView name = Ui.text(this, "Sistema y apps", 16, Look.text(), Gravity.START);
            name.setPadding(dp(14), 0, 0, 0);
            line.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            line.addView(Ui.text(this, size(rest), 14, GREY, Gravity.END));
            items.add(line);
        }
        items.add("Archivos más grandes");
        List<Entry> top = new ArrayList<>(s.big);
        top.sort((a, b) -> Long.compare(b.size, a.size));
        for (Entry e : top) if (e.f.exists()) items.add(e);
    }

    private String crumb() {
        if (dir.equals(ROOT)) return "Almacenamiento";
        String r = dir.getPath();
        if (r.startsWith(ROOT.getPath())) return "Almacenamiento" + r.substring(ROOT.getPath().length()).replace("/", "  ›  ");
        return r.replace("/", "  ›  ");
    }

    private View headerView() {
        if (screen == HOME && !selecting) return homeHeader();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        String text = selecting ? picked.size() + (picked.size() == 1 ? " seleccionado" : " seleccionados") : title();
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(dp(8), dp(30), dp(8), dp(4));
        actions.addView(Ui.icon(this, R.drawable.ic_back, this::back), dp(52), dp(52));
        TextView t = Ui.text(this, text, 24, Look.text(), Gravity.START);
        t.setTypeface(Look.bold());
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        t.setPadding(dp(6), 0, dp(6), 0);
        actions.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        if (selecting) {
            TextView cancel = Ui.text(this, "Cancelar", 17, Look.text(), Gravity.CENTER);
            cancel.setTypeface(Look.bold());
            cancel.setPadding(dp(16), dp(10), dp(16), dp(10));
            cancel.setOnClickListener(v -> {
                if (pickMode) { setResult(RESULT_CANCELED); finish(); return; }
                selecting = false;
                picked.clear();
                reload();
            });
            actions.addView(cancel);
        } else {
            if (screen == HOME) {
                actions.addView(Ui.icon(this, R.drawable.ic_restore, () -> {
                    startScan(true);
                    Util.toast(this, "Actualizando…");
                }), dp(52), dp(52));
            }
            if (screen == APPS) actions.addView(Ui.icon(this, R.drawable.ic_more, () ->
                    new Ui.Menu(this).add("Mostrar apps del sistema", R.drawable.ic_android, showSystem, () -> {
                        showSystem = !showSystem;
                        reload();
                    }).show()), dp(52), dp(52));
            if (screen == FOLDER || screen == CATEGORY || screen == RECENT || screen == TRASH || screen == APPS || screen == FAV || screen == SEARCH)
                actions.addView(Ui.icon(this, R.drawable.ic_search, () ->
                        Util.ask(this, "Buscar", query, s -> { query = s; reload(); })), dp(52), dp(52));
            if (screen == FOLDER) actions.addView(Ui.icon(this, R.drawable.ic_sort, this::sortMenu), dp(52), dp(52));
            if (screen == FOLDER) actions.addView(Ui.icon(this, R.drawable.ic_add, this::addMenu), dp(52), dp(52));
            if (screen == TRASH && !items.isEmpty()) {
                TextView clear = Ui.text(this, "Vaciar", 16, Ui.BLUE, Gravity.CENTER);
                clear.setTypeface(Look.bold());
                clear.setPadding(dp(14), dp(10), dp(14), dp(10));
                clear.setOnClickListener(v -> Util.confirm(this, "¿Eliminar para siempre todo lo de la papelera?", () -> {
                    File[] all = Store.TRASH.listFiles();
                    if (all != null) Store.destroy(Arrays.asList(all));
                    reload();
                }));
                actions.addView(clear);
            }
        }
        box.addView(actions, new LinearLayout.LayoutParams(-1, dp(86)));
        if (screen == FOLDER && !selecting) {
            TextView crumbs = Ui.text(this, crumb(), 13, GREY, Gravity.START);
            crumbs.setSingleLine(true);
            crumbs.setEllipsize(android.text.TextUtils.TruncateAt.START);
            crumbs.setPadding(dp(26), 0, dp(20), dp(8));
            box.addView(crumbs);
        }
        if (!query.isEmpty() && !selecting) {
            TextView clear = Ui.text(this, "✕  Quitar búsqueda: " + query, 14, Ui.BLUE, Gravity.CENTER);
            clear.setPadding(0, dp(10), 0, dp(10));
            clear.setOnClickListener(v -> { query = ""; reload(); });
            box.addView(clear);
        }
        return box;
    }

    // ---- Rows ----

    private static String ext(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        return dot < 0 ? "" : n.substring(dot + 1);
    }

    private static final class Art {
        final android.graphics.drawable.Drawable d;
        final boolean cover;
        Art(android.graphics.drawable.Drawable d, boolean cover) { this.d = d; this.cover = cover; }
    }

    private final android.util.LruCache<String, Art> arts = new android.util.LruCache<>(300);
    private final Set<String> noArt = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    private final java.util.concurrent.ExecutorService artPool = java.util.concurrent.Executors.newFixedThreadPool(2);

    private void applyArt(Holder h, Art a) {
        h.icon.setColorFilter(null);
        h.icon.setPadding(0, 0, 0, 0);
        h.icon.setImageDrawable(a.d);
        if (a.cover) {
            h.icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
            h.icon.setBackground(Ui.round(this, 0xFF333333, 10));
            h.icon.setClipToOutline(true);
        } else {
            h.icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            h.icon.setBackground(null);
            h.icon.setClipToOutline(false);
        }
        h.iconBg = -1;
    }

    /** Shows what the file really contains: the icon of an APK, the cover of a song, the first picture of a folder. */
    private void loadArt(Holder h, File f, int c) {
        final boolean apk = f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".apk");
        if (!(apk || c == AUD || f.isDirectory())) return;
        final String key = f.getPath() + "|" + f.lastModified();
        Art have = arts.get(key);
        if (have != null) { applyArt(h, have); h.icon.setTag(key); return; }
        if (noArt.contains(key)) return;
        h.icon.setTag(key);
        artPool.execute(() -> {
            Art made = null;
            try {
                if (apk) {
                    android.content.pm.PackageManager pm = getPackageManager();
                    android.content.pm.PackageInfo pi = pm.getPackageArchiveInfo(f.getPath(), 0);
                    if (pi != null && pi.applicationInfo != null) {
                        pi.applicationInfo.sourceDir = f.getPath();
                        pi.applicationInfo.publicSourceDir = f.getPath();
                        made = new Art(pi.applicationInfo.loadIcon(pm), false);
                    }
                } else if (c == AUD) {
                    android.media.MediaMetadataRetriever mr = new android.media.MediaMetadataRetriever();
                    try {
                        mr.setDataSource(f.getPath());
                        byte[] pic = mr.getEmbeddedPicture();
                        if (pic != null) {
                            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                            o.inSampleSize = 4;
                            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
                            if (b != null) made = new Art(new android.graphics.drawable.BitmapDrawable(getResources(), b), true);
                        }
                    } finally { mr.release(); }
                } else {
                    File[] kids = f.listFiles();
                    if (kids != null) {
                        Arrays.sort(kids, (x, y) -> x.getName().compareToIgnoreCase(y.getName()));
                        for (File k : kids) {
                            if (k.isFile() && Util.isMedia(k) && !PhotoLock.is(k)) {
                                android.graphics.Bitmap b = Util.load(k, 160);
                                if (b != null) { made = new Art(new android.graphics.drawable.BitmapDrawable(getResources(), b), true); break; }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) { }
            if (made == null) { noArt.add(key); return; }
            final Art art = made;
            arts.put(key, art);
            h.icon.post(() -> { if (key.equals(h.icon.getTag())) applyArt(h, art); });
        });
    }

    private int categoryOf(File f) { return f.isDirectory() ? -1 : classify(f.getName()); }

    private View row(View old, File f, long fsize, long ftime) {
        Holder h;
        FrameLayout outer;
        if (old != null && old.getTag() instanceof Holder) {
            outer = (FrameLayout) old;
            h = (Holder) old.getTag();
        } else {
            outer = new FrameLayout(this);
            outer.setPadding(dp(12), dp(4), dp(12), dp(4));
            h = new Holder();
            h.line = new LinearLayout(this);
            h.line.setGravity(Gravity.CENTER_VERTICAL);
            h.line.setPadding(dp(16), dp(10), dp(16), dp(10));
            h.icon = new ImageView(this);
            h.line.addView(h.icon, dp(44), dp(44));
            LinearLayout words = new LinearLayout(this);
            words.setOrientation(LinearLayout.VERTICAL);
            words.setPadding(dp(16), 0, dp(8), 0);
            h.name = Ui.text(this, "", 16, Look.text(), Gravity.START);
            h.name.setMaxLines(1);
            h.name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            words.addView(h.name);
            h.detail = Ui.text(this, "", 13, GREY, Gravity.START);
            words.addView(h.detail);
            h.line.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            h.check = Ui.text(this, "", 20, GREY, Gravity.CENTER);
            h.line.addView(h.check);
            outer.addView(h.line, -1, -2);
            outer.setTag(h);
        }
        boolean on = picked.contains(f);
        int lineColor = on ? (Ui.BLUE & 0xFFFFFF | 0x55000000) : Look.card();
        if (h.lineBg != lineColor) { h.line.setBackground(Ui.round(this, lineColor, 18)); h.lineBg = lineColor; }
        int c = categoryOf(f);
        boolean visual = c == IMG || c == VID;
        android.graphics.drawable.Drawable badge = f.isFile() ? Archives.badge(this, f.getName()) : null;
        if (badge != null) {
            h.icon.setTag(null);
            h.icon.setColorFilter(null);
            h.icon.setClipToOutline(false);
            h.icon.setPadding(0, 0, 0, 0);
            h.icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            h.icon.setBackground(null);
            h.iconBg = 0;
            h.icon.setImageDrawable(badge);
        } else if (visual) {
            h.icon.setColorFilter(null);
            h.icon.setPadding(0, 0, 0, 0);
            h.icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if (h.iconBg != 0xFF333333) { h.icon.setBackground(Ui.round(this, 0xFF333333, 10)); h.iconBg = 0xFF333333; }
            h.icon.setClipToOutline(true);
            Thumbs.load(h.icon, f, ftime >= 0 ? ftime : f.lastModified(), 160);
        } else {
            h.icon.setTag(null);
            h.icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            h.icon.setClipToOutline(false);
            h.icon.setImageResource(f.isDirectory() ? R.drawable.ic_folder : CAT_ICONS[c]);
            h.icon.setColorFilter(Color.WHITE);
            h.icon.setPadding(dp(9), dp(9), dp(9), dp(9));
            int ic = f.isDirectory() ? 0xFFF0A93B : CAT_COLORS[c];
            if (h.iconBg != ic) { h.icon.setBackground(Ui.round(this, ic, 12)); h.iconBg = ic; }
            loadArt(h, f, c);
        }
        String name = f.getName();
        if (screen == TRASH && name.indexOf('_') > 0) name = name.substring(name.indexOf('_') + 1);
        h.name.setText(name);
        String detail;
        if (f.isDirectory()) detail = "Carpeta  ·  " + DateFormat.format("d MMM yyyy", f.lastModified());
        else detail = size(fsize >= 0 ? fsize : f.length()) + "  ·  "
                + DateFormat.format("d MMM yyyy", ftime >= 0 ? ftime : f.lastModified());
        h.detail.setText(detail);
        h.check.setText(selecting ? (on ? "✓" : "○") : "");
        h.check.setTextColor(on ? Ui.BLUE : GREY);
        h.line.setOnClickListener(v -> tap(f));
        h.line.setOnLongClickListener(v -> {
            if (pickMode) {
                if (!picked.remove(f)) picked.add(f);
                header = null;
                buttons();
                adapter.notifyDataSetChanged();
            } else if (!selecting) { selecting = true; tap(f); }
            return true;
        });
        return outer;
    }

    private void tap(File f) {
        if (selecting && !(pickMode && f.isDirectory())) {
            if (!picked.remove(f)) picked.add(f);
            header = null;
            buttons();
            adapter.notifyDataSetChanged();
        } else if (f.isDirectory()) {
            dir = f;
            screen = FOLDER;
            query = "";
            reload();
            list.setSelection(0);
        } else if (screen != TRASH && Archives.isArchive(f)) {
            startActivity(new Intent(this, ArchiveViewActivity.class).putExtra("path", f.getPath()));
        } else open(f);
    }

    private void open(File f) {
        if (Util.isMedia(f)) {
            List<File> around = new ArrayList<>();
            for (Object o : items) {
                File x = o instanceof Entry ? ((Entry) o).f : o instanceof File ? (File) o : null;
                if (x != null && Util.isMedia(x)) around.add(x);
            }
            ViewerActivity.sequence = around;
            startActivity(new Intent(this, ViewerActivity.class).putExtra("path", f.getPath()));
            return;
        }
        if (screen == TRASH) {
            Util.toast(this, "Restaura el archivo para poder abrirlo");
            return;
        }
        Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(ArchiveProvider.uri(f), ArchiveProvider.mime(f))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(view);
        } catch (ActivityNotFoundException | SecurityException e) {
            Util.toast(this, "No hay una app para abrir este archivo");
        }
    }

    // ---- Adding ----

    private void addMenu() {
        new Ui.Menu(this)
                .add("Importar archivos", R.drawable.ic_download, () -> startActivityForResult(
                        new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), PICK))
                .add("Nueva carpeta", R.drawable.ic_folder, () -> newFolder(dir, this::reload))
                .show();
    }

    private void newFolder(File in, Runnable done) {
        Util.ask(this, "Nueva carpeta", "En «" + (in.equals(ROOT) ? "Almacenamiento" : in.getName()) + "»", "Nombre de la carpeta", "Crear", "", s -> {
            File n = new File(in, s.replace('/', '_'));
            if (n.exists() || !n.mkdirs()) Util.toast(this, "No se pudo crear (¿ya existe?)");
            invalidate();
            done.run();
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request == SAVE_APK && result == RESULT_OK && data != null && data.getData() != null) { writeApk(data.getData()); return; }
        if (request != PICK || result != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            ClipData clip = data.getClipData();
            for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
        } else if (data.getData() != null) uris.add(data.getData());
        if (uris.isEmpty()) return;
        final File target = dir;
        busy.setVisibility(View.VISIBLE);
        new Thread(() -> {
            int failed = 0;
            List<File> made = new ArrayList<>();
            for (Uri u : uris) {
                File f = copy(u, target);
                if (f == null) failed++; else made.add(f);
            }
            Util.scan(this, made.toArray(new File[0]));
            final int bad = failed;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                busy.setVisibility(View.GONE);
                Util.toast(this, bad > 0 ? "No se pudieron importar: " + bad
                        : uris.size() == 1 ? "Archivo importado" : uris.size() + " archivos importados");
                invalidate();
                startScan(true);
                reload();
            });
        }).start();
    }

    private File copy(Uri u, File into) {
        String name = "archivo";
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
        } catch (RuntimeException ignored) { }
        name = name.replace('/', '_');
        if (name.startsWith(".")) name = "_" + name;
        File out = Util.unique(into, name);
        try (InputStream in = getContentResolver().openInputStream(u); OutputStream o = new FileOutputStream(out)) {
            if (in == null) return null;
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
            return out;
        } catch (IOException | RuntimeException e) {
            out.delete();
            return null;
        }
    }

    // ---- Selection ----

    private static boolean locked(File f) {
        if (!f.isDirectory()) return false;
        File parent = f.getParentFile();
        return Library.isProtected(f) || (parent != null && parent.equals(ROOT) && f.getName().equals("Android"));
    }

    private void buttons() {
        barContent();
        if (tabs != null) buildTabs();
    }

    private void barContent() {
        bar.removeAllViews();
        if (pickMode) {
            bar.setVisibility(View.VISIBLE);
            always(picked.isEmpty() ? "Marca archivos" : "Agregar (" + picked.size() + ")", R.drawable.ic_check, () -> {
                if (picked.isEmpty()) { Util.toast(this, "Toca los archivos que quieres enviar"); return; }
                String[] ps = new String[picked.size()];
                int i = 0;
                for (File f : picked) ps[i++] = f.getPath();
                setResult(RESULT_OK, new Intent().putExtra("paths", ps));
                finish();
            });
            return;
        }
        boolean paste = !selecting && screen == FOLDER && !FileOps.clip.isEmpty();
        bar.setVisibility(selecting || paste ? View.VISIBLE : View.GONE);
        if (paste) {
            int n = FileOps.clip.size();
            always("Pegar (" + n + ")", R.drawable.ic_paste, () -> FileOps.paste(this, dir, () -> {
                invalidate();
                startScan(true);
                reload();
            }));
            always("Descartar", R.drawable.ic_close, () -> { FileOps.clear(); reload(); });
            return;
        }
        if (!selecting) return;
        if (screen == TRASH) {
            action("Restaurar", R.drawable.ic_restore, () -> {
                Store.restore(this, picked);
                done();
            });
            action("Eliminar", R.drawable.ic_trash, () -> Util.confirm(this, "¿Eliminar para siempre lo seleccionado?", () -> {
                Store.destroy(picked);
                done();
            }));
            return;
        }
        boolean files = true;
        for (File f : picked) if (f.isDirectory()) files = false;
        if (files) action("Enviar", R.drawable.ic_send, this::share);
        action("Bluetooth", R.drawable.ic_bluetooth, () -> BtHub.sendFiles(this, new ArrayList<>(picked)));
        action("Mover", R.drawable.ic_move, this::move);
        if (picked.size() == 1) action("Renombrar", R.drawable.ic_edit, this::rename);
        action("Borrar", R.drawable.ic_trash, this::delete);
        action("Más", R.drawable.ic_more, this::moreMenu);
    }

    private void always(String name, int icon, Runnable run) {
        TextView t = Ui.text(this, name, 13, Look.text(), Gravity.CENTER);
        t.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        t.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(Look.text()));
        t.setPadding(0, dp(8), 0, dp(4));
        t.setOnClickListener(v -> run.run());
        bar.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
    }

    // ---- Copy, compress, extract, properties, sort (the archive module) ----

    private void moreMenu() {
        List<File> sel = new ArrayList<>(picked);
        boolean one = sel.size() == 1 && Archives.isArchive(sel.get(0));
        Ui.Menu m = new Ui.Menu(this).title(sel.size() + (sel.size() == 1 ? " seleccionado" : " seleccionados"));
        m.add("Copiar", R.drawable.ic_copy, () -> { FileOps.set(sel, false); done(false); Util.toast(this, "Copiado: abre la carpeta de destino y toca Pegar"); });
        m.add("Cortar", R.drawable.ic_cut, () -> {
            if (refuseLocked()) return;
            FileOps.set(sel, true);
            done(false);
            Util.toast(this, "Cortado: abre la carpeta de destino y toca Pegar");
        });
        m.add("Comprimir", R.drawable.ic_archive, () -> ArchiveDialogs.compress(this, sel, parentOf(sel.get(0)), () -> done(true)));
        if (one) {
            File arc = sel.get(0);
            m.line();
            m.add("Extraer aquí", R.drawable.ic_extract, () -> ArchiveDialogs.extract(this, arc, null, arc.getParentFile(), false, () -> done(true)));
            m.add("Extraer en carpeta «" + Archives.baseName(arc.getName()) + "»", R.drawable.ic_folder,
                    () -> ArchiveDialogs.extract(this, arc, null, arc.getParentFile(), true, () -> done(true)));
            m.add("Extraer en…", R.drawable.ic_move, () -> Pick.folder(this, arc.getParentFile(), "Extraer aquí",
                    f -> ArchiveDialogs.extract(this, arc, null, f, false, () -> done(true))));
            m.add("Comprobar integridad", R.drawable.ic_check, () -> ArchiveDialogs.test(this, arc));
        }
        m.line();
        m.add("Seleccionar todo", R.drawable.ic_selectall, () -> {
            for (Object o : items) {
                File f = o instanceof Entry ? ((Entry) o).f : o instanceof File ? (File) o : null;
                if (f != null) picked.add(f);
            }
            header = null;
            buttons();
            adapter.notifyDataSetChanged();
        });
        boolean allFav = true;
        for (File f : sel) if (!Store.isFavorite(f)) allFav = false;
        final boolean unfav = allFav;
        m.add(unfav ? "Quitar de favoritos" : "Favorito", R.drawable.ic_heart, () -> { Store.setFavorite(sel, !unfav); done(false); });
        m.add("Propiedades", R.drawable.ic_info, () -> ArchiveDialogs.properties(this, sel));
        m.show();
    }

    private File parentOf(File f) {
        File p = f.getParentFile();
        return p != null && p.canWrite() ? p : ROOT;
    }

    private void done(boolean rescan) {
        selecting = false;
        picked.clear();
        if (rescan) { invalidate(); startScan(true); }
        reload();
    }

    private int sortKey() { return getSharedPreferences("archive", MODE_PRIVATE).getInt("sort", 0); }
    private boolean sortDesc() { return getSharedPreferences("archive", MODE_PRIVATE).getBoolean("desc", false); }

    private Comparator<File> sorter() {
        int key = sortKey();
        boolean desc = sortDesc();
        Comparator<File> by;
        switch (key) {
            case 1: by = (a, b) -> Long.compare(a.length(), b.length()); break;
            case 2: by = (a, b) -> Long.compare(a.lastModified(), b.lastModified()); break;
            case 3: by = (a, b) -> {
                int c = ext(a).compareTo(ext(b));
                return c != 0 ? c : a.getName().compareToIgnoreCase(b.getName());
            }; break;
            default: by = (a, b) -> a.getName().compareToIgnoreCase(b.getName());
        }
        return desc ? by.reversed() : by;
    }

    private void sortMenu() {
        String[] names = {"Nombre", "Tamaño", "Fecha", "Tipo"};
        Ui.Menu m = new Ui.Menu(this).title("Ordenar por");
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            m.add(names[i], R.drawable.ic_sort, sortKey() == i, () -> {
                getSharedPreferences("archive", MODE_PRIVATE).edit().putInt("sort", k).apply();
                reload();
            });
        }
        m.line();
        m.add("Orden descendente", R.drawable.ic_sort, sortDesc(), () -> {
            getSharedPreferences("archive", MODE_PRIVATE).edit().putBoolean("desc", !sortDesc()).apply();
            reload();
        });
        m.show();
    }

    /** Drops files that were moved, renamed or deleted from the cached lists, so the screen is right before the rescan ends. */
    private void forget(Set<File> gone) {
        Scan s = last;
        if (s == null || gone.isEmpty()) return;
        for (List<Entry> l : s.cat) l.removeIf(e -> gone.contains(e.f));
        s.recent.removeIf(e -> gone.contains(e.f));
        s.big.removeIf(e -> gone.contains(e.f));
    }

    private void done() {
        forget(new HashSet<>(picked));
        selecting = false;
        picked.clear();
        invalidate();
        startScan(true);
        reload();
    }

    private boolean refuseLocked() {
        for (File f : picked) if (locked(f)) {
            Util.toast(this, "Esta carpeta del sistema no se puede mover, renombrar ni borrar");
            return true;
        }
        return false;
    }

    private void action(String name, int icon, Runnable run) {
        TextView t = Ui.text(this, name, 13, Look.text(), Gravity.CENTER);
        t.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        t.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(Look.text()));
        t.setPadding(0, dp(8), 0, dp(4));
        t.setAlpha(picked.isEmpty() ? 0.4f : 1f);
        t.setOnClickListener(v -> { if (!picked.isEmpty()) run.run(); });
        bar.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private void delete() {
        if (refuseLocked()) return;
        List<File> files = new ArrayList<>(), dirs = new ArrayList<>();
        for (File f : picked) {
            if (f.isDirectory() || !f.getPath().startsWith(ROOT.getPath() + "/")) dirs.add(f); // drives have no recycle bin
            else files.add(f);
        }
        String msg = dirs.isEmpty() ? "¿Enviar lo seleccionado a la papelera de reciclaje?"
                : "¿Eliminar para siempre las carpetas seleccionadas con todo su contenido?"
                + (files.isEmpty() ? "" : "\nLos archivos sueltos irán a la papelera.");
        Runnable go = () -> {
            int failed = files.isEmpty() ? 0 : Store.trash(this, files);
            for (File d : dirs) deleteAll(d);
            for (File d : dirs) if (d.exists()) failed++;
            if (failed > 0) Util.toast(this, "No se pudieron borrar: " + failed + ". Android protege esas carpetas (sistema o datos de otras apps).");
            done();
        };
        if (dirs.isEmpty()) Util.confirmTrash(this, files, "papelera de reciclaje", go);
        else Util.confirm(this, msg, go);
    }

    private void deleteAll(File f) {
        File[] all = f.listFiles();
        if (all != null) for (File c : all) deleteAll(c);
        Util.forceDelete(f);
        if (!f.isDirectory()) Util.scan(this, f);
    }

    private void share() {
        Shares.ask(this, new ArrayList<>(picked), this::shareOriginal);
    }

    private void shareOriginal() {
        ArrayList<Uri> uris = new ArrayList<>();
        for (File f : picked) uris.add(ArchiveProvider.uri(f));
        Intent send = new Intent(uris.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE).setType("*/*");
        if (uris.size() == 1) send.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        ClipData clip = ClipData.newRawUri("", uris.get(0));
        for (int i = 1; i < uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
        send.setClipData(clip);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, "Enviar"));
    }

    private void rename() {
        if (refuseLocked()) return;
        File f = picked.iterator().next();
        String full = f.getName();
        int dot = f.isFile() ? full.lastIndexOf('.') : -1;
        String suffix = dot > 0 ? full.substring(dot) : "";
        Util.ask(this, "Renombrar", dot > 0 ? full.substring(0, dot) : full, s -> {
            File n = new File(f.getParentFile(), s.replace('/', '_') + suffix);
            if (n.exists() || !f.renameTo(n)) Util.toast(this, "No se pudo renombrar");
            else Util.scan(this, f, n);
            done();
        });
    }

    /** Folder chooser: walks the phone's folders; "Mover aquí" moves the selection into the one shown. */
    private void move() {
        if (refuseLocked()) return;
        chooseFolder(volumeOf(picked.iterator().next()), volumeOf(picked.iterator().next()));
    }

    private void chooseFolder(File cur, File base) {
        List<File> subs = new ArrayList<>();
        File[] all = cur.listFiles();
        if (all != null) for (File f : all) if (f.isDirectory() && !f.getName().startsWith(".")) {
            boolean inside = false;
            for (File p : picked) if (p.equals(f)) inside = true;
            if (!inside) subs.add(f);
        }
        subs.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        List<String> names = new ArrayList<>();
        if (!cur.equals(base)) names.add("⬆  Atrás");
        for (File f : subs) names.add("📁  " + f.getName());
        String where = cur.equals(base) ? (base.equals(ROOT) ? "Almacenamiento" : volumeName(base))
                : cur.getPath().substring(base.getPath().length() + 1).replace("/", "  ›  ");
        new Dlg(this).setTitle(where)
                .setItems(names.toArray(new String[0]), (d, i) -> {
                    if (!cur.equals(base)) {
                        if (i == 0) { chooseFolder(cur.getParentFile(), base); return; }
                        i--;
                    }
                    chooseFolder(subs.get(i), base);
                })
                .setPositiveButton("Mover aquí", (d, w) -> {
                    int failed = 0;
                    for (File f : picked) if (!Util.move(this, f, cur)) failed++;
                    if (failed > 0) Util.toast(this, "No se pudieron mover: " + failed + ". Android protege esas carpetas (sistema o datos de otras apps).");
                    done();
                })
                .setNeutralButton("Nueva carpeta", (d, w) -> newFolder(cur, () -> chooseFolder(cur, base)))
                .setNegativeButton("Cancelar", null).show();
    }

    // ---- Navigation ----

    private void back() {
        if (drawer.isOpen()) { drawer.close(); return; }
        if (pickMode) {
            if (screen == HOME || (screen == FOLDER && isRoot(dir) && query.isEmpty())) { setResult(RESULT_CANCELED); finish(); return; }
        } else if (selecting) { selecting = false; picked.clear(); reload(); return; }
        if (screen == SEARCH) go(HOME, ROOT, 0);
        else if (!query.isEmpty()) { query = ""; reload(); }
        else if (screen == HOME) finish();
        else if (screen == FOLDER && !isRoot(dir)) { dir = dir.getParentFile(); reload(); list.setSelection(0); }
        else go(HOME, ROOT, 0);
    }

    @Override public void onBackPressed() { back(); }
}
