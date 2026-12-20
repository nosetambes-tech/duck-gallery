package com.duck.gallery;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.MediaMetadataRetriever;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.duck.gallery.MusicService.Song;

/** Music library and player: songs, albums, artists, favorites, playlists, queue, equalizer, speed and sleep timer. */
public class MusicActivity extends Activity implements MusicService.Listener {
    private static final int GREY = 0xFF999999;
    private static final String FAV = "Favoritas";

    private static final class Group {
        String name, sub, kind; // kind: album, artist, list
        int count;
        Song cover;
    }

    private static final class Actions { }

    private List<Song> all = new ArrayList<>();
    private final List<Object> items = new ArrayList<>();
    private int tab;
    private String drillKind, drillName, query = "";
    private SharedPreferences prefs;

    private ListView list;
    private BaseAdapter adapter;
    private TextView empty, headTitle;
    private LinearLayout chips, mini;
    private FrameLayout root;
    private View player;
    private ImageView miniArt, miniPlay;
    private TextView miniTitle, miniSub;
    private final Handler ticker = new Handler(Looper.getMainLooper());
    private final ExecutorService artPool = Executors.newFixedThreadPool(3);
    private final LruCache<String, Bitmap> artCache = new LruCache<>(120);

    // player views
    private ImageView pArt, pPlay, pShuffle, pRepeat, pFav;
    private TextView pTitle, pSub, pNow, pTotal, pSpeed, pTimer;
    private SeekBar pSeek;
    private boolean dragging;

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        prefs = getSharedPreferences("music", MODE_PRIVATE);
        root = new FrameLayout(this);
        root.setFitsSystemWindows(true);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        root.addView(page, -1, -1);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(20), dp(8), 0);
        top.addView(Ui.icon(this, R.drawable.ic_menu, this::drawer), dp(48), dp(48));
        headTitle = Ui.text(this, "Música", 24, Look.text(), Gravity.START);
        headTitle.setTypeface(Typeface.DEFAULT_BOLD);
        headTitle.setMaxLines(1);
        headTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        headTitle.setPadding(dp(6), 0, dp(6), 0);
        top.addView(headTitle, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(Ui.icon(this, R.drawable.ic_search, () -> Util.ask(this, "Buscar música", query, s -> { query = s; rebuild(); })), dp(48), dp(48));
        top.addView(Ui.icon(this, R.drawable.ic_sort, this::sortMenu), dp(48), dp(48));
        top.addView(Ui.icon(this, R.drawable.ic_more, this::moreMenu), dp(48), dp(48));
        page.addView(top, -1, dp(76));

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        chips = new LinearLayout(this);
        chips.setPadding(dp(12), dp(4), dp(12), dp(8));
        hs.addView(chips);
        page.addView(hs, -1, -2);
        String[] names = {"Canciones", "Álbumes", "Artistas", "Favoritas", "Listas"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView c = Ui.text(this, names[i], 15, Look.text(), Gravity.CENTER);
            c.setPadding(dp(16), dp(9), dp(16), dp(9));
            c.setOnClickListener(v -> { tab = idx; drillKind = null; drillName = null; rebuild(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(8);
            chips.addView(c, lp);
        }

        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(90));
        adapter = new BaseAdapter() {
            public int getCount() { return items.size(); }
            public Object getItem(int i) { return items.get(i); }
            public long getItemId(int i) { return i; }
            @Override public View getView(int i, View old, ViewGroup parent) { return row(items.get(i)); }
        };
        list.setAdapter(adapter);
        page.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        empty = Ui.text(this, "", 15, GREY, Gravity.CENTER);
        empty.setPadding(dp(40), dp(80), dp(40), 0);
        root.addView(empty, new FrameLayout.LayoutParams(-1, -1));

        buildMini();
        setContentView(root);
        MusicService.listener = this;

        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.READ_MEDIA_AUDIO") != PackageManager.PERMISSION_GRANTED) need.add("android.permission.READ_MEDIA_AUDIO");
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) need.add("android.permission.POST_NOTIFICATIONS");
        }
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 5);
        loadLibrary();
        handleView(getIntent());
        changed();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleView(i);
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) { loadLibrary(); }

    @Override protected void onResume() {
        super.onResume();
        MusicService.listener = this;
        tick();
        changed();
    }

    @Override protected void onPause() {
        super.onPause();
        ticker.removeCallbacksAndMessages(null);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (MusicService.listener == this) MusicService.listener = null;
        artPool.shutdownNow();
    }

    private int dp(float v) { return Ui.dp(this, v); }

    // ---- Opening a single file from another app ----

    private void handleView(Intent in) {
        if (in == null || !Intent.ACTION_VIEW.equals(in.getAction()) || in.getData() == null) return;
        Uri u = in.getData();
        String path = null, name = null;
        if ("file".equals(u.getScheme())) path = u.getPath();
        else {
            try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME, "_data"}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    name = c.getString(0);
                    int d = c.getColumnIndex("_data");
                    if (d >= 0) path = c.getString(d);
                }
            } catch (RuntimeException ignored) { }
        }
        List<Song> queue = new ArrayList<>();
        int at = 0;
        if (path != null && new File(path).isFile()) {
            File f = new File(path);
            File[] sibs = f.getParentFile().listFiles(x -> x.isFile() && isAudio(x.getName()));
            if (sibs != null) {
                Arrays.sort(sibs, (a, c) -> a.getName().compareToIgnoreCase(c.getName()));
                for (File s : sibs) { if (s.equals(f)) at = queue.size(); queue.add(fromFile(s)); }
            }
        }
        if (queue.isEmpty()) {
            Song s = new Song();
            s.uri = u;
            s.path = path;
            s.title = name != null ? name : u.getLastPathSegment();
            queue.add(s);
        }
        MusicService.play(this, queue, at);
        in.setData(null);
        showPlayer();
    }

    private static boolean isAudio(String n) {
        n = n.toLowerCase(Locale.ROOT);
        for (String e : new String[]{".mp3", ".m4a", ".aac", ".flac", ".wav", ".ogg", ".opus", ".wma", ".amr", ".mid"}) if (n.endsWith(e)) return true;
        return false;
    }

    private static Song fromFile(File f) {
        Song s = new Song();
        s.path = f.getPath();
        s.uri = Uri.fromFile(f);
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        s.title = dot > 0 ? n.substring(0, dot) : n;
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(f.getPath());
            String t = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            String a = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            String al = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (t != null && !t.isEmpty()) s.title = t;
            if (a != null) s.artist = a;
            if (al != null) s.album = al;
            if (d != null) s.duration = Long.parseLong(d);
        } catch (Exception ignored) {
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
        return s;
    }

    // ---- Library ----

    private void loadLibrary() {
        new Thread(() -> {
            List<Song> found = new ArrayList<>();
            String[] cols = {MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.DATE_ADDED};
            try (Cursor c = getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols,
                    MediaStore.Audio.Media.IS_MUSIC + "!=0 AND " + MediaStore.Audio.Media.DURATION + ">10000", null, null)) {
                while (c != null && c.moveToNext()) {
                    Song s = new Song();
                    s.id = c.getLong(0);
                    s.title = c.getString(1) == null ? "" : c.getString(1);
                    s.artist = c.getString(2) == null || c.getString(2).equals("<unknown>") ? "Artista desconocido" : c.getString(2);
                    s.album = c.getString(3) == null ? "" : c.getString(3);
                    s.albumId = c.getLong(4);
                    s.duration = c.getLong(5);
                    s.path = c.getString(6);
                    s.uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, s.id);
                    found.add(s);
                    s.date = c.getLong(7);
                }
            } catch (RuntimeException ignored) { }
            if (found.isEmpty()) walk(Util.ROOT, found, 0);
            runOnUiThread(() -> { all = found; rebuild(); });
        }).start();
    }

    private void walk(File dir, List<Song> out, int depth) {
        File[] all2 = dir.listFiles();
        if (all2 == null || depth > 8 || out.size() > 5000) return;
        for (File f : all2) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) { if (!f.getName().equals("Android")) walk(f, out, depth + 1); }
            else if (isAudio(f.getName()) && f.length() > 20_000) {
                Song s = new Song();
                s.path = f.getPath();
                s.uri = Uri.fromFile(f);
                String n = f.getName();
                s.title = n.substring(0, n.lastIndexOf('.'));
                s.artist = "Artista desconocido";
                s.date = f.lastModified() / 1000;
                out.add(s);
            }
        }
    }

    // ---- Playlists (a small file, by song path) ----

    private File listsFile() { return new File(Store.HOME, "playlists.json"); }

    private JSONObject lists() {
        try (java.io.FileInputStream in = new java.io.FileInputStream(listsFile())) {
            byte[] d = new byte[(int) listsFile().length()];
            int n = 0;
            while (n < d.length) { int r = in.read(d, n, d.length - n); if (r < 0) break; n += r; }
            return new JSONObject(new String(d, 0, n, "UTF-8"));
        } catch (Exception e) { return new JSONObject(); }
    }

    private void saveLists(JSONObject o) {
        try {
            listsFile().getParentFile().mkdirs();
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(listsFile())) { out.write(o.toString().getBytes("UTF-8")); }
        } catch (Exception e) { Util.toast(this, "No se pudo guardar la lista"); }
    }

    private List<String> listPaths(String name) {
        List<String> out = new ArrayList<>();
        JSONArray a = lists().optJSONArray(name);
        if (a != null) for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
        return out;
    }

    private void putList(String name, List<String> paths) {
        JSONObject o = lists();
        try { o.put(name, new JSONArray(paths)); } catch (Exception ignored) { }
        saveLists(o);
    }

    private boolean isFavorite(Song s) { return s.path != null && listPaths(FAV).contains(s.path); }

    private void toggleFavorite(Song s) {
        if (s.path == null) { Util.toast(this, "Esta canción no se puede guardar"); return; }
        List<String> l = listPaths(FAV);
        if (!l.remove(s.path)) l.add(s.path);
        putList(FAV, l);
        rebuild();
        changed();
    }

    private void addToList(Song s) {
        if (s.path == null) { Util.toast(this, "Esta canción no se puede guardar"); return; }
        JSONObject o = lists();
        List<String> names = new ArrayList<>();
        for (Iterator<String> it = o.keys(); it.hasNext(); ) { String k = it.next(); if (!k.equals(FAV)) names.add(k); }
        Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
        List<String> labels = new ArrayList<>(names);
        labels.add("＋ Nueva lista…");
        new Dlg(this).setTitle("Añadir a lista").setItems(labels.toArray(new String[0]), (d, i) -> {
            if (i == names.size()) {
                Util.ask(this, "Nueva lista", "", "Nombre de la lista", "Crear", "", n -> add(n.trim(), s));
            } else add(names.get(i), s);
        }).setNegativeButton("Cancelar", null).show();
    }

    private void add(String name, Song s) {
        if (name.isEmpty() || name.equals(FAV)) { Util.toast(this, "Ese nombre no es válido"); return; }
        List<String> l = listPaths(name);
        if (!l.contains(s.path)) l.add(s.path);
        putList(name, l);
        Util.toast(this, "Añadida a «" + name + "»");
        rebuild();
    }

    // ---- What is shown ----

    private int sortKey() { return prefs.getInt("sort", 0); }

    private void rebuild() {
        items.clear();
        String q = query.toLowerCase(Locale.ROOT);
        for (int i = 0; i < chips.getChildCount(); i++) {
            boolean on = i == tab && drillKind == null;
            TextView c = (TextView) chips.getChildAt(i);
            c.setBackground(Ui.round(this, on ? Ui.BLUE : Look.card(), 18));
            c.setTextColor(on ? Color.WHITE : Look.text());
        }
        headTitle.setText(drillName != null ? drillName : "Música");
        List<Song> songs = new ArrayList<>();
        if (drillKind == null && tab == 0) songs = filter(all, q);
        else if (drillKind == null && tab == 3) songs = filter(byPaths(listPaths(FAV)), q);
        else if (drillKind != null) {
            for (Song s : all) {
                if (drillKind.equals("album") && s.album.equals(drillName)) songs.add(s);
                else if (drillKind.equals("artist") && s.artist.equals(drillName)) songs.add(s);
            }
            if (drillKind.equals("list")) songs = byPaths(listPaths(drillName));
            songs = filter(songs, q);
        }
        if (drillKind == null && (tab == 1 || tab == 2)) {
            Map<String, Group> map = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (Song s : filter(all, q)) {
                String key = tab == 1 ? s.album : s.artist;
                if (key.isEmpty()) key = tab == 1 ? "Sin álbum" : "Artista desconocido";
                Group g = map.get(key);
                if (g == null) {
                    g = new Group();
                    g.name = key;
                    g.kind = tab == 1 ? "album" : "artist";
                    g.cover = s;
                    g.sub = tab == 1 ? s.artist : "";
                    map.put(key, g);
                }
                g.count++;
            }
            items.addAll(map.values());
        } else if (drillKind == null && tab == 4) {
            items.add("new");
            JSONObject o = lists();
            List<String> names = new ArrayList<>();
            for (Iterator<String> it = o.keys(); it.hasNext(); ) { String k = it.next(); if (!k.equals(FAV)) names.add(k); }
            Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
            for (String n : names) {
                Group g = new Group();
                g.name = n;
                g.kind = "list";
                List<Song> in = byPaths(listPaths(n));
                g.count = in.size();
                g.cover = in.isEmpty() ? null : in.get(0);
                items.add(g);
            }
        } else {
            sort(songs);
            if (!songs.isEmpty()) items.add(new Actions());
            items.addAll(songs);
        }
        shown = songs;
        empty.setText(!items.isEmpty() && !(items.size() == 1 && "new".equals(items.get(0))) ? "" :
                all.isEmpty() ? "No se encontró música en el teléfono" : tab == 3 ? "Aún no tienes canciones favoritas.\nToca ⋯ en una canción y elige Favorita." : "No hay nada aquí");
        adapter.notifyDataSetChanged();
    }

    private List<Song> shown = new ArrayList<>();

    private List<Song> filter(List<Song> in, String q) {
        if (q.isEmpty()) return new ArrayList<>(in);
        List<Song> out = new ArrayList<>();
        for (Song s : in) if (s.title.toLowerCase(Locale.ROOT).contains(q) || s.artist.toLowerCase(Locale.ROOT).contains(q)
                || s.album.toLowerCase(Locale.ROOT).contains(q)) out.add(s);
        return out;
    }

    private List<Song> byPaths(List<String> paths) {
        Map<String, Song> byPath = new HashMap<>();
        for (Song s : all) if (s.path != null) byPath.put(s.path, s);
        List<Song> out = new ArrayList<>();
        for (String p : paths) { Song s = byPath.get(p); if (s != null) out.add(s); }
        return out;
    }

    private void sort(List<Song> l) {
        Comparator<Song> by;
        switch (sortKey()) {
            case 1: by = (a, b) -> a.artist.compareToIgnoreCase(b.artist); break;
            case 2: by = (a, b) -> a.album.compareToIgnoreCase(b.album); break;
            case 3: by = (a, b) -> Long.compare(b.date, a.date); break;
            case 4: by = (a, b) -> Long.compare(b.duration, a.duration); break;
            default: by = (a, b) -> a.title.compareToIgnoreCase(b.title);
        }
        if (drillKind != null && drillKind.equals("list") || tab == 3) return; // lists keep the order they were made in
        Collections.sort(l, by);
    }

    private void sortMenu() {
        String[] n = {"Título", "Artista", "Álbum", "Más recientes", "Duración"};
        Ui.Menu m = new Ui.Menu(this).title("Ordenar por");
        for (int i = 0; i < n.length; i++) {
            final int k = i;
            m.add(n[i], R.drawable.ic_sort, sortKey() == i, () -> { prefs.edit().putInt("sort", k).apply(); rebuild(); });
        }
        m.show();
    }

    private final SideDrawer drawer = new SideDrawer(this);

    private void drawer() {
        String[] names = {"Canciones", "Álbumes", "Artistas", "Favoritas", "Listas"};
        int[] icons = {R.drawable.ic_music, R.drawable.ic_folder, R.drawable.ic_heart, R.drawable.ic_heart, R.drawable.ic_list};
        icons[1] = R.drawable.ic_archive;
        icons[2] = R.drawable.ic_usage;
        drawer.open("Música", d -> {
            for (int i = 0; i < names.length; i++) {
                final int k = i;
                d.entry(icons[i], names[i], tab == i && drillKind == null, () -> { tab = k; drillKind = null; drillName = null; rebuild(); });
            }
            d.section("Reproducción");
            d.entry(R.drawable.ic_queue, "Cola de reproducción", false, this::queueDialog);
            d.entry(R.drawable.ic_tune, "Ecualizador", false, this::equalizerDialog);
            d.entry(R.drawable.ic_timer, "Temporizador", false, this::timerDialog);
            d.entry(R.drawable.ic_speed, "Velocidad", false, this::speedDialog);
            d.section("Biblioteca");
            d.entry(R.drawable.ic_search, "Buscar música", false, () -> Util.ask(this, "Buscar música", query, s -> { query = s; rebuild(); }));
            d.entry(R.drawable.ic_sort, "Ordenar por…", false, this::sortMenu);
            d.entry(R.drawable.ic_restore, "Actualizar biblioteca", false, () -> { loadLibrary(); Util.toast(this, "Buscando música…"); });
        });
    }

    private void moreMenu() {
        new Ui.Menu(this)
                .add("Ecualizador", R.drawable.ic_tune, this::equalizerDialog)
                .add("Temporizador", R.drawable.ic_timer, this::timerDialog)
                .add("Velocidad", R.drawable.ic_speed, this::speedDialog)
                .add("Cola de reproducción", R.drawable.ic_queue, this::queueDialog)
                .add("Actualizar biblioteca", R.drawable.ic_restore, () -> { loadLibrary(); Util.toast(this, "Buscando música…"); })
                .show();
    }

    // ---- Rows ----

    private static final class Holder {
        ImageView art, more;
        TextView title, sub;
    }

    private View row(Object o) {
        if (o instanceof Actions) return actionsRow();
        if ("new".equals(o)) {
            LinearLayout r = simpleRow(R.drawable.ic_add, "Crear lista nueva", "Agrupa tus canciones como quieras");
            r.setOnClickListener(v -> Util.ask(this, "Nueva lista", "", "Nombre de la lista", "Crear", "", n -> {
                n = n.trim();
                if (n.isEmpty() || n.equals(FAV)) { Util.toast(this, "Ese nombre no es válido"); return; }
                putList(n, listPaths(n));
                rebuild();
            }));
            return r;
        }
        Holder h = new Holder();
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(16), dp(7), dp(8), dp(7));
        h.art = new ImageView(this);
        h.art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        h.art.setClipToOutline(true);
        line.addView(h.art, dp(50), dp(50));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(14), 0, dp(6), 0);
        h.title = Ui.text(this, "", 16, Look.text(), Gravity.START);
        h.title.setMaxLines(1);
        h.title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(h.title);
        h.sub = Ui.text(this, "", 13, GREY, Gravity.START);
        h.sub.setMaxLines(1);
        h.sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(h.sub);
        line.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        h.more = Ui.icon(this, R.drawable.ic_more, null);
        h.more.setColorFilter(GREY);
        line.addView(h.more, dp(40), dp(40));

        if (o instanceof Group) {
            Group g = (Group) o;
            h.title.setText(g.name);
            h.sub.setText((g.sub == null || g.sub.isEmpty() ? "" : g.sub + "  ·  ") + g.count + (g.count == 1 ? " canción" : " canciones"));
            art(h.art, g.cover, 150);
            line.setOnClickListener(v -> { drillKind = g.kind; drillName = g.name; rebuild(); list.setSelection(0); });
            if (g.kind.equals("list")) {
                h.more.setOnClickListener(v -> listMenu(g));
                line.setOnLongClickListener(v -> { listMenu(g); return true; });
            } else h.more.setVisibility(View.GONE);
            return line;
        }
        Song s = (Song) o;
        MusicService svc = MusicService.inst;
        boolean now = svc != null && svc.current() != null && svc.current().uri.equals(s.uri);
        h.title.setText(s.title);
        h.title.setTextColor(now ? Ui.BLUE : Look.text());
        h.sub.setText(s.artist + (s.duration > 0 ? "  ·  " + time((int) s.duration) : ""));
        art(h.art, s, 150);
        line.setOnClickListener(v -> playFrom(s));
        h.more.setOnClickListener(v -> songMenu(s));
        line.setOnLongClickListener(v -> { songMenu(s); return true; });
        return line;
    }

    private LinearLayout simpleRow(int icon, String title, String sub) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(16), dp(7), dp(16), dp(7));
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(Color.WHITE);
        i.setPadding(dp(13), dp(13), dp(13), dp(13));
        i.setBackground(Ui.round(this, Ui.BLUE, 14));
        r.addView(i, dp(50), dp(50));
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setPadding(dp(14), 0, 0, 0);
        TextView t = Ui.text(this, title, 16, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        w.addView(t);
        w.addView(Ui.text(this, sub, 13, GREY, Gravity.START));
        r.addView(w);
        return r;
    }

    private View actionsRow() {
        LinearLayout r = new LinearLayout(this);
        r.setPadding(dp(14), dp(4), dp(14), dp(8));
        TextView play = pill("▶  Reproducir todo", true);
        play.setOnClickListener(v -> { if (!shown.isEmpty()) start(shown, 0, false); });
        TextView mix = pill("Aleatorio", false);
        mix.setOnClickListener(v -> { if (!shown.isEmpty()) start(shown, new Random().nextInt(shown.size()), true); });
        LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, dp(44), 3);
        a.rightMargin = dp(8);
        r.addView(play, a);
        r.addView(mix, new LinearLayout.LayoutParams(0, dp(44), 2));
        return r;
    }

    private TextView pill(String text, boolean primary) {
        TextView t = Ui.text(this, text, 15, primary ? Color.WHITE : Look.text(), Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setBackground(Ui.round(this, primary ? Ui.BLUE : Look.card(), 22));
        return t;
    }

    private void listMenu(Group g) {
        new Ui.Menu(this).title(g.name)
                .add("Renombrar", R.drawable.ic_edit, () -> Util.ask(this, "Renombrar lista", g.name, n -> {
                    n = n.trim();
                    if (n.isEmpty() || n.equals(FAV) || n.equals(g.name)) return;
                    JSONObject o = lists();
                    try { o.put(n, o.get(g.name)); o.remove(g.name); } catch (Exception ignored) { }
                    saveLists(o);
                    rebuild();
                }))
                .add("Eliminar lista", R.drawable.ic_trash, () -> Util.confirm(this, "¿Eliminar la lista «" + g.name + "»? Las canciones no se borran.", () -> {
                    JSONObject o = lists();
                    o.remove(g.name);
                    saveLists(o);
                    rebuild();
                }))
                .show();
    }

    private void songMenu(Song s) {
        MusicService svc = MusicService.inst;
        new Ui.Menu(this).title(s.title)
                .add("Reproducir", R.drawable.ic_play, () -> playFrom(s))
                .add("Reproducir a continuación", R.drawable.ic_queue, () -> { if (svc != null && svc.current() != null) { svc.addNext(s); Util.toast(this, "Sonará a continuación"); } else playFrom(s); })
                .add("Añadir a la cola", R.drawable.ic_queue, () -> { if (svc != null && svc.current() != null) { svc.addLast(s); Util.toast(this, "Añadida a la cola"); } else playFrom(s); })
                .add("Añadir a lista…", R.drawable.ic_playlist_add, () -> addToList(s))
                .add(isFavorite(s) ? "Quitar de favoritas" : "Favorita", isFavorite(s) ? R.drawable.ic_heart : R.drawable.ic_heart_line, () -> toggleFavorite(s))
                .line()
                .add("Compartir", R.drawable.ic_send, () -> {
                    if (s.path == null) return;
                    Intent send = new Intent(Intent.ACTION_SEND).setType("audio/*").putExtra(Intent.EXTRA_STREAM, ArchiveProvider.uri(new File(s.path)))
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(send, "Enviar"));
                })
                .add("Enviar por Bluetooth", R.drawable.ic_bluetooth, () -> { if (s.path != null) BtHub.sendFiles(this, java.util.Collections.singletonList(new File(s.path))); })
                .add("Detalles", R.drawable.ic_info, () -> new Dlg(this).setTitle(s.title)
                        .setMessage("Artista: " + s.artist + "\nÁlbum: " + s.album + "\nDuración: " + time((int) s.duration) + "\n\n" + s.path)
                        .setPositiveButton("Cerrar", null).show())
                .show();
    }

    // ---- Playing ----

    private void playFrom(Song s) {
        List<Song> src = shown.contains(s) ? shown : all;
        start(src, src.indexOf(s), false);
    }

    private void start(List<Song> songs, int index, boolean shuffle) {
        MusicService.play(this, new ArrayList<>(songs), Math.max(0, index));
        final MusicService svc = MusicService.inst;
        if (svc != null) svc.setShuffle(shuffle);
        else ticker.postDelayed(() -> { if (MusicService.inst != null) MusicService.inst.setShuffle(shuffle); }, 400);
    }

    // ---- Cover art ----

    private void art(ImageView v, Song s, int px) {
        v.setBackground(Ui.round(this, Look.card(), 12));
        v.setPadding(0, 0, 0, 0);
        v.setImageDrawable(null);
        if (s == null) { placeholder(v); return; }
        String key = s.uri + "|" + px;
        v.setTag(key);
        Bitmap hit = artCache.get(key);
        if (hit != null) { v.setImageBitmap(hit); return; }
        placeholder(v);
        artPool.execute(() -> {
            Bitmap b = null;
            try {
                if (Build.VERSION.SDK_INT >= 29 && s.id > 0) b = getContentResolver().loadThumbnail(s.uri, new Size(px, px), null);
            } catch (Exception ignored) { }
            if (b == null) b = MusicService.embeddedArt(s, px);
            final Bitmap res = b;
            if (res == null) return;
            artCache.put(key, res);
            v.post(() -> { if (key.equals(v.getTag())) { v.setPadding(0, 0, 0, 0); v.setColorFilter(null); v.setImageBitmap(res); } });
        });
    }

    private void placeholder(ImageView v) {
        v.setImageResource(R.drawable.ic_music);
        v.setColorFilter(GREY);
        v.setPadding(dp(12), dp(12), dp(12), dp(12));
    }

    // ---- Mini player ----

    private void buildMini() {
        mini = new LinearLayout(this);
        mini.setGravity(Gravity.CENTER_VERTICAL);
        mini.setPadding(dp(10), dp(6), dp(6), dp(6));
        mini.setBackground(Ui.round(this, Look.bar(), 32));
        mini.setElevation(dp(6));
        miniArt = new ImageView(this);
        miniArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        miniArt.setClipToOutline(true);
        mini.addView(miniArt, dp(44), dp(44));
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setPadding(dp(12), 0, dp(6), 0);
        miniTitle = Ui.text(this, "", 15, Look.text(), Gravity.START);
        miniTitle.setTypeface(Typeface.DEFAULT_BOLD);
        miniTitle.setMaxLines(1);
        miniTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        miniSub = Ui.text(this, "", 12, GREY, Gravity.START);
        miniSub.setMaxLines(1);
        w.addView(miniTitle);
        w.addView(miniSub);
        mini.addView(w, new LinearLayout.LayoutParams(0, -2, 1));
        miniPlay = Ui.icon(this, R.drawable.ic_play, () -> { MusicService s = MusicService.inst; if (s != null) { if (s.playing()) s.pause(); else s.resume(); } });
        mini.addView(miniPlay, dp(46), dp(46));
        mini.addView(Ui.icon(this, R.drawable.ic_next, () -> { MusicService s = MusicService.inst; if (s != null) s.next(); }), dp(46), dp(46));
        mini.setOnClickListener(v -> showPlayer());
        mini.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, dp(60), Gravity.BOTTOM);
        lp.setMargins(dp(10), 0, dp(10), dp(10));
        root.addView(mini, lp);
    }

    // ---- Full player ----

    private void showPlayer() {
        if (player == null) buildPlayer();
        player.setVisibility(View.VISIBLE);
        changed();
    }

    private void buildPlayer() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setBackgroundColor(Look.background());
        p.setClickable(true);
        p.setPadding(dp(20), dp(24), dp(20), dp(12));

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView down = Ui.icon(this, R.drawable.ic_back, this::back);
        down.setRotation(-90);
        top.addView(down, dp(44), dp(44));
        TextView t = Ui.text(this, "Reproduciendo", 17, Look.text(), Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(Ui.icon(this, R.drawable.ic_queue, this::queueDialog), dp(44), dp(44));
        p.addView(top, -1, dp(48));

        pArt = new ImageView(this);
        pArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        pArt.setClipToOutline(true);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, 0, 1);
        al.setMargins(dp(10), dp(14), dp(10), dp(14));
        p.addView(pArt, al);

        pTitle = Ui.text(this, "", 22, Look.text(), Gravity.CENTER);
        pTitle.setTypeface(Typeface.DEFAULT_BOLD);
        pTitle.setMaxLines(2);
        pTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        p.addView(pTitle);
        pSub = Ui.text(this, "", 15, GREY, Gravity.CENTER);
        pSub.setMaxLines(1);
        pSub.setPadding(0, dp(2), 0, dp(6));
        p.addView(pSub);

        pSeek = new SeekBar(this);
        pSeek.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
        pSeek.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
        pSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int v, boolean user) { if (user) pNow.setText(time(v)); }
            public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                MusicService svc = MusicService.inst;
                if (svc != null) svc.seek(s.getProgress());
            }
        });
        p.addView(pSeek);
        LinearLayout times = new LinearLayout(this);
        pNow = Ui.text(this, "0:00", 12, GREY, Gravity.START);
        pTotal = Ui.text(this, "0:00", 12, GREY, Gravity.END);
        times.addView(pNow, new LinearLayout.LayoutParams(0, -2, 1));
        times.addView(pTotal, new LinearLayout.LayoutParams(0, -2, 1));
        times.setPadding(dp(8), 0, dp(8), 0);
        p.addView(times);

        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        pShuffle = Ui.icon(this, R.drawable.ic_shuffle, () -> { MusicService s = MusicService.inst; if (s != null) s.setShuffle(!s.shuffle()); });
        controls.addView(pShuffle, dp(50), dp(50));
        controls.addView(Ui.icon(this, R.drawable.ic_prev, () -> { MusicService s = MusicService.inst; if (s != null) s.prev(); }), dp(56), dp(56));
        pPlay = Ui.icon(this, R.drawable.ic_play, () -> { MusicService s = MusicService.inst; if (s != null) { if (s.playing()) s.pause(); else s.resume(); } });
        pPlay.setBackground(Ui.round(this, Ui.BLUE, 36));
        pPlay.setColorFilter(Color.WHITE);
        pPlay.setPadding(dp(18), dp(18), dp(18), dp(18));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(dp(72), dp(72));
        pl.setMargins(dp(10), 0, dp(10), 0);
        controls.addView(pPlay, pl);
        controls.addView(Ui.icon(this, R.drawable.ic_next, () -> { MusicService s = MusicService.inst; if (s != null) s.next(); }), dp(56), dp(56));
        pRepeat = Ui.icon(this, R.drawable.ic_repeat, () -> { MusicService s = MusicService.inst; if (s != null) s.cycleRepeat(); });
        controls.addView(pRepeat, dp(50), dp(50));
        p.addView(controls, -1, dp(84));

        LinearLayout extra = new LinearLayout(this);
        extra.setGravity(Gravity.CENTER);
        extra.setBackground(Ui.round(this, Look.bar(), 28));
        extra.setPadding(dp(6), dp(4), dp(6), dp(4));
        LinearLayout sp = labeled(R.drawable.ic_speed, this::speedDialog);
        pSpeed = (TextView) sp.getChildAt(1);
        extra.addView(sp, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout tm = labeled(R.drawable.ic_timer, this::timerDialog);
        pTimer = (TextView) tm.getChildAt(1);
        extra.addView(tm, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout eqv = labeled(R.drawable.ic_tune, this::equalizerDialog);
        ((TextView) eqv.getChildAt(1)).setText("Ecualizador");
        extra.addView(eqv, new LinearLayout.LayoutParams(0, -2, 1));
        pFav = Ui.icon(this, R.drawable.ic_heart_line, () -> { MusicService s = MusicService.inst; if (s != null && s.current() != null) toggleFavorite(s.current()); });
        LinearLayout fv = new LinearLayout(this);
        fv.setOrientation(LinearLayout.VERTICAL);
        fv.setGravity(Gravity.CENTER_HORIZONTAL);
        fv.addView(pFav, dp(36), dp(36));
        fv.addView(Ui.text(this, "Favorita", 11, GREY, Gravity.CENTER));
        extra.addView(fv, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout ad = labeled(R.drawable.ic_playlist_add, () -> { MusicService s = MusicService.inst; if (s != null && s.current() != null) addToList(s.current()); });
        ((TextView) ad.getChildAt(1)).setText("A lista");
        extra.addView(ad, new LinearLayout.LayoutParams(0, -2, 1));
        p.addView(extra, -1, dp(64));

        player = p;
        root.addView(p, -1, -1);
    }

    private LinearLayout labeled(int icon, Runnable run) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.addView(Ui.icon(this, icon, null), dp(36), dp(36));
        l.addView(Ui.text(this, "", 11, GREY, Gravity.CENTER));
        l.setOnClickListener(v -> run.run());
        return l;
    }

    @Override public void changed() {
        if (mini == null) return;
        MusicService s = MusicService.inst;
        Song now = s == null ? null : s.current();
        mini.setVisibility(now == null || (player != null && player.getVisibility() == View.VISIBLE) ? View.GONE : View.VISIBLE);
        list.setPadding(0, 0, 0, dp(now == null ? 16 : 84));
        if (now != null) {
            miniTitle.setText(now.title);
            miniSub.setText(now.artist);
            miniPlay.setImageResource(s.playing() ? R.drawable.ic_pause : R.drawable.ic_play);
            art(miniArt, now, 120);
        }
        if (player != null && now != null) {
            pTitle.setText(now.title);
            pSub.setText(now.artist + (now.album.isEmpty() ? "" : "  ·  " + now.album));
            if (s.art() != null) { pArt.setImageBitmap(s.art()); pArt.setPadding(0, 0, 0, 0); pArt.setColorFilter(null); } else art(pArt, now, 600);
            pArt.setBackground(Ui.round(this, Look.card(), 28));
            pPlay.setImageResource(s.playing() ? R.drawable.ic_pause : R.drawable.ic_play);
            pShuffle.setColorFilter(s.shuffle() ? Ui.BLUE : GREY);
            pRepeat.setImageResource(s.repeat() == 2 ? R.drawable.ic_repeat_one : R.drawable.ic_repeat);
            pRepeat.setColorFilter(s.repeat() == 0 ? GREY : Ui.BLUE);
            pSpeed.setText(String.format(Locale.US, "%.2f×", s.speed()).replace(".00×", ".0×").replaceAll("(\\.\\d)0×", "$1×"));
            pFav.setImageResource(isFavorite(now) ? R.drawable.ic_heart : R.drawable.ic_heart_line);
            pFav.setColorFilter(isFavorite(now) ? 0xFFEF5A6F : Look.text());
            timerText(s);
            pSeek.setMax(Math.max(1, s.duration()));
            pTotal.setText(time(s.duration()));
        }
        adapter.notifyDataSetChanged();
    }

    private void timerText(MusicService s) {
        if (pTimer == null) return;
        if (s.sleepAfterSong()) pTimer.setText("Fin canción");
        else if (s.sleepAt() > 0) pTimer.setText(Math.max(1, (s.sleepAt() - System.currentTimeMillis() + 59_999) / 60_000) + " min");
        else pTimer.setText("Temporizador");
    }

    private void tick() {
        ticker.removeCallbacksAndMessages(null);
        MusicService s = MusicService.inst;
        if (s != null && player != null && player.getVisibility() == View.VISIBLE && !dragging) {
            pSeek.setProgress(s.position());
            pNow.setText(time(s.position()));
            pTotal.setText(time(s.duration()));
            timerText(s);
        }
        ticker.postDelayed(this::tick, 500);
    }

    private static String time(int ms) {
        int s = Math.max(0, ms / 1000);
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    // ---- Advanced dialogs ----

    private MusicService needService() {
        MusicService s = MusicService.inst;
        if (s == null || s.current() == null) Util.toast(this, "Primero reproduce una canción");
        return s == null || s.current() == null ? null : s;
    }

    private void speedDialog() {
        MusicService s = needService();
        if (s == null) return;
        float[] v = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
        String[] n = new String[v.length];
        int sel = 2;
        for (int i = 0; i < v.length; i++) { n[i] = v[i] + "×"; if (Math.abs(v[i] - s.speed()) < 0.01f) sel = i; }
        new Dlg(this).setTitle("Velocidad de reproducción")
                .setSingleChoiceItems(n, sel, (d, i) -> { s.setSpeed(v[i]); d.dismiss(); }).show();
    }

    private void timerDialog() {
        MusicService s = needService();
        if (s == null) return;
        String[] n = {"Desactivar", "15 minutos", "30 minutos", "45 minutos", "1 hora", "1 hora 30 min", "Al terminar esta canción"};
        int[] m = {0, 15, 30, 45, 60, 90, -1};
        new Dlg(this).setTitle("Apagar la música…").setItems(n, (d, i) -> {
            if (m[i] == -1) s.sleepAfterThisSong(); else s.sleepIn(m[i]);
            Util.toast(this, m[i] == 0 ? "Temporizador desactivado" : m[i] == -1 ? "Se detendrá al terminar la canción" : "Se detendrá en " + n[i]);
        }).show();
    }

    private void queueDialog() {
        MusicService s = needService();
        if (s == null) return;
        List<Song> q = s.upcoming();
        String[] n = new String[q.size()];
        for (int i = 0; i < n.length; i++) n[i] = (i == s.queuePos() ? "▶  " : (i + 1) + ".  ") + q.get(i).title + " — " + q.get(i).artist;
        AlertDialog d = new AlertDialog.Builder(this).setTitle("Cola (" + q.size() + ")  ·  toca para saltar, mantén para quitar")
                .setItems(n, (dd, i) -> s.jump(i)).setPositiveButton("Cerrar", null).create();
        d.getListView().setOnItemLongClickListener((p, v, i, id) -> {
            if (i == s.queuePos()) { Util.toast(this, "Es la canción actual"); return true; }
            s.removeAt(i);
            d.dismiss();
            queueDialog();
            return true;
        });
        d.show();
        d.getListView().setSelection(Math.max(0, s.queuePos() - 2));
    }

    private void equalizerDialog() {
        MusicService s = needService();
        if (s == null) return;
        Equalizer eq = s.equalizer();
        if (eq == null) {
            Intent sys = new Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
                    .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, s.audioSession()).putExtra(AudioEffect.EXTRA_PACKAGE_NAME, getPackageName());
            if (sys.resolveActivity(getPackageManager()) != null) startActivity(sys);
            else Util.toast(this, "Este teléfono no tiene ecualizador");
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        CheckBox on = new CheckBox(this);
        on.setText("Ecualizador activado");
        on.setTextColor(Look.text());
        on.setChecked(prefs.getBoolean("eqOn", false));
        on.setOnCheckedChangeListener((b, c) -> s.eqEnabled(c));
        box.addView(on);
        short[] range = eq.getBandLevelRange();
        List<SeekBar> bars = new ArrayList<>();
        int nPresets = eq.getNumberOfPresets();
        if (nPresets > 0) {
            HorizontalScrollView hs = new HorizontalScrollView(this);
            LinearLayout row = new LinearLayout(this);
            hs.addView(row);
            for (short pset = 0; pset < nPresets; pset++) {
                final short ps = pset;
                TextView c = Ui.text(this, eq.getPresetName(pset), 13, Look.text(), Gravity.CENTER);
                c.setPadding(dp(12), dp(7), dp(12), dp(7));
                c.setBackground(Ui.round(this, Look.card(), 16));
                c.setOnClickListener(v -> {
                    try { eq.usePreset(ps); } catch (RuntimeException ignored) { }
                    for (short b = 0; b < bars.size(); b++) {
                        short lvl = eq.getBandLevel(b);
                        bars.get(b).setProgress(lvl - range[0]);
                        s.eqBand(b, lvl);
                    }
                    on.setChecked(true);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.rightMargin = dp(6);
                row.addView(c, lp);
            }
            box.addView(hs);
        }
        for (short b = 0; b < eq.getNumberOfBands(); b++) {
            final short band = b;
            int hz = eq.getCenterFreq(b) / 1000;
            TextView label = Ui.text(this, hz >= 1000 ? (hz / 1000f) + " kHz" : hz + " Hz", 12, GREY, Gravity.START);
            label.setPadding(0, dp(8), 0, 0);
            box.addView(label);
            SeekBar sb = new SeekBar(this);
            sb.setMax(range[1] - range[0]);
            sb.setProgress(eq.getBandLevel(b) - range[0]);
            sb.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
            sb.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar x, int v, boolean user) { if (user) { s.eqBand(band, (short) (v + range[0])); on.setChecked(true); } }
                public void onStartTrackingTouch(SeekBar x) { }
                public void onStopTrackingTouch(SeekBar x) { }
            });
            bars.add(sb);
            box.addView(sb);
        }
        BassBoost bass = s.bassBoost();
        if (bass != null && bass.getStrengthSupported()) {
            TextView label = Ui.text(this, "Graves", 12, GREY, Gravity.START);
            label.setPadding(0, dp(12), 0, 0);
            box.addView(label);
            SeekBar sb = new SeekBar(this);
            sb.setMax(1000);
            sb.setProgress(prefs.getInt("bass", 0));
            sb.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
            sb.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar x, int v, boolean user) { if (user) { s.bassStrength((short) v); on.setChecked(true); } }
                public void onStartTrackingTouch(SeekBar x) { }
                public void onStopTrackingTouch(SeekBar x) { }
            });
            box.addView(sb);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new Dlg(this).setTitle("Ecualizador").setView(sv).setPositiveButton("Listo", null).show();
    }

    // ---- Back ----

    private void back() {
        if (drawer.isOpen()) { drawer.close(); return; }
        if (player != null && player.getVisibility() == View.VISIBLE) { player.setVisibility(View.GONE); changed(); }
        else if (drillKind != null) { drillKind = null; drillName = null; rebuild(); }
        else if (!query.isEmpty()) { query = ""; rebuild(); }
        else finish();
    }

    @Override public void onBackPressed() { back(); }
}
