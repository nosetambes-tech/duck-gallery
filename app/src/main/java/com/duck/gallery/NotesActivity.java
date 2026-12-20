package com.duck.gallery;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Notes: text or checklist, with title, notebook, tags, colour, pin, archive, trash, reminder,
 * photo, voice recording and attached files.
 * A note is <id>.txt or <id>.lst (lines "[ ] item" / "[x] item") plus <id>.meta, <id>.jpg, <id>.m4a, <id>.files/.
 */
public class NotesActivity extends Activity {
    static final File DIR = new File(Store.HOME, "notes");
    private static final int GREY = 0xFF999999;
    private static final int PICK_TEXT = 1, PICK_PHOTO = 2, TAKE_PHOTO = 3, ASK_MIC = 4, PICK_FILE = 6;
    private static final int ALL = 0, ARCHIVE = 1, TRASHED = 2;
    private static final String[] SORTS = {"Título (ascendente)", "Título (descendente)", "Fecha de creación (ascendente)",
            "Fecha de creación (descendente)", "Fecha de modificación (ascendente)", "Fecha de modificación (descendente)"};
    private static final String[] COLOR_NAMES = {"Sin color", "Rojo", "Naranja", "Amarillo", "Verde", "Azul", "Morado", "Rosa", "Gris"};
    private static final int[] COLORS = {0, 0xFFE57373, 0xFFFFB74D, 0xFFFFF176, 0xFF81C784, 0xFF64B5F6, 0xFFBA68C8, 0xFFF06292, 0xFF90A4AE};

    private static final class Note {
        String id, title, preview, book, tags;
        File file, photo, voice;
        long time;
        boolean list, pin, arch, del, hid, alarm;
        int color, files;
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private FrameLayout stage;
    private View drawer;

    // list state
    private int view = ALL, sort = 5;
    private String query = "", bookFilter, tagFilter;
    private boolean grid, showHidden, selecting;
    private final Set<String> selected = new LinkedHashSet<>();

    // editor state
    private boolean editing, checklist, savedList, force, metaDirty, startMic, startPhoto;
    private String id, saved = "";
    private Properties meta = new Properties();
    private EditText body, titleEt;
    private LinearLayout rows, attach, holder;
    private Uri camera;
    private MediaRecorder rec;
    private long recStart;
    private MediaPlayer player;
    private final ArrayList<String> hist = new ArrayList<>();
    private int hpos;
    private boolean applying;
    private long lastEdit;

    @Override protected void onCreate(Bundle state) {
        Look.apply(this);
        super.onCreate(state);
        prefs = getSharedPreferences("notes", MODE_PRIVATE);
        grid = prefs.getBoolean("grid", false);
        showHidden = prefs.getBoolean("hidden", false);
        sort = prefs.getInt("sort", 5);
        stage = new FrameLayout(this);
        stage.setFitsSystemWindows(true);
        setContentView(stage);
        showList();
        openFromIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent in) {
        super.onNewIntent(in);
        openFromIntent(in);
    }

    private void openFromIntent(Intent in) {
        String o = in == null ? null : in.getStringExtra("open");
        if (o == null || !new File(DIR, o + ".txt").exists() && !new File(DIR, o + ".lst").exists()) return;
        in.removeExtra("open");
        open(o, false, false, false);
    }

    @Override protected void onPause() {
        super.onPause();
        if (editing) {
            stopRecording();
            stopPlayer();
            persist();
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        stopPlayer();
        if (rec != null) stopRecording();
    }

    private int dp(float v) { return Ui.dp(this, v); }
    private File part(String ext) { return new File(DIR, id + ext); }

    private static String read(File f) {
        try (Reader r = new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8)) {
            StringBuilder b = new StringBuilder();
            char[] buf = new char[8192];
            for (int n; (n = r.read(buf)) > 0; ) b.append(buf, 0, n);
            return b.toString();
        } catch (IOException e) {
            return "";
        }
    }

    private static void deleteTree(File f) {
        File[] all = f.listFiles();
        if (all != null) for (File c : all) deleteTree(c);
        f.delete();
    }

    private static void eraseNote(Context c, String noteId) {
        for (String ext : new String[]{".txt", ".lst", ".jpg", ".m4a", ".rec", ".meta"}) new File(DIR, noteId + ext).delete();
        deleteTree(new File(DIR, noteId + ".files"));
        NoteAlarm.cancel(c, noteId);
    }

    // ---- Notebooks and tags ----

    private List<String> names(String file) {
        List<String> out = new ArrayList<>();
        for (String s : read(new File(DIR, file)).split("\n")) if (!s.trim().isEmpty()) out.add(s.trim());
        Collections.sort(out, String::compareToIgnoreCase);
        return out;
    }

    private void saveNames(String file, List<String> list) {
        DIR.mkdirs();
        try (Writer w = new OutputStreamWriter(new FileOutputStream(new File(DIR, file)), StandardCharsets.UTF_8)) {
            for (String s : list) w.write(s + "\n");
        } catch (IOException ignored) { }
    }

    private List<String> books() { return names("_libretas.cfg"); }
    private List<String> allTags() { return names("_etiquetas.cfg"); }

    // ---- Reading notes ----

    private List<Note> notes() {
        List<Note> out = new ArrayList<>();
        File[] all = DIR.listFiles();
        String q = query.toLowerCase(Locale.ROOT);
        if (all != null) for (File f : all) {
            String n = f.getName();
            boolean list = n.endsWith(".lst");
            if (!list && !n.endsWith(".txt")) continue;
            Note note = new Note();
            note.id = n.substring(0, n.length() - 4);
            Properties m = Store.read(new File(DIR, note.id + ".meta"));
            note.file = f;
            note.list = list;
            note.time = f.lastModified();
            note.pin = m.containsKey("pin");
            note.arch = m.containsKey("arch");
            note.del = m.containsKey("del");
            note.hid = m.containsKey("hid");
            note.alarm = m.getProperty("alarm", "0").length() > 1 && Long.parseLong(m.getProperty("alarm", "0")) > System.currentTimeMillis();
            note.book = m.getProperty("book");
            note.tags = m.getProperty("tags", "");
            try { note.color = Integer.parseInt(m.getProperty("color", "0")); } catch (NumberFormatException e) { note.color = 0; }
            if (view == ALL && (note.arch || note.del || (note.hid && !showHidden))) continue;
            if (view == ARCHIVE && (!note.arch || note.del)) continue;
            if (view == TRASHED && !note.del) continue;
            if (bookFilter != null && !bookFilter.equals(note.book)) continue;
            if (tagFilter != null && !Arrays.asList(note.tags.split(",")).contains(tagFilter)) continue;
            File photo = new File(DIR, note.id + ".jpg"), voice = new File(DIR, note.id + ".m4a");
            note.photo = photo.exists() ? photo : null;
            note.voice = voice.exists() ? voice : null;
            String[] att = new File(DIR, note.id + ".files").list();
            note.files = att == null ? 0 : att.length;
            String text = read(f);
            StringBuilder plain = new StringBuilder();
            if (list) {
                for (String line : text.split("\n")) {
                    if (line.length() < 4) continue;
                    plain.append(line.startsWith("[x]") ? "☑ " : "☐ ").append(line.substring(4)).append('\n');
                }
            } else plain.append(text.trim());
            String bodyText = plain.toString().trim();
            String title = m.getProperty("title", "").trim();
            if (!q.isEmpty() && !(title + "\n" + bodyText + "\n" + note.tags).toLowerCase(Locale.ROOT).contains(q)) continue;
            if (!title.isEmpty()) {
                note.title = title;
                note.preview = bodyText;
            } else {
                int nl = bodyText.indexOf('\n');
                note.title = nl < 0 ? bodyText : bodyText.substring(0, nl).trim();
                note.preview = nl < 0 ? "" : bodyText.substring(nl + 1).trim();
            }
            if (note.title.isEmpty()) note.title = note.photo != null ? "Nota con foto" : note.voice != null ? "Nota de voz" : "Sin título";
            out.add(note);
        }
        Comparator<Note> by;
        switch (sort) {
            case 0: by = (a, b) -> a.title.compareToIgnoreCase(b.title); break;
            case 1: by = (a, b) -> b.title.compareToIgnoreCase(a.title); break;
            case 2: by = (a, b) -> a.id.compareTo(b.id); break;
            case 3: by = (a, b) -> b.id.compareTo(a.id); break;
            case 4: by = (a, b) -> Long.compare(a.time, b.time); break;
            default: by = (a, b) -> Long.compare(b.time, a.time);
        }
        final Comparator<Note> order = by;
        out.sort((a, b) -> a.pin != b.pin ? (a.pin ? -1 : 1) : order.compare(a, b));
        return out;
    }

    // ---- List ----

    private String listTitle() {
        if (bookFilter != null) return bookFilter;
        if (tagFilter != null) return "#" + tagFilter;
        return view == ARCHIVE ? "Archivo" : view == TRASHED ? "Eliminadas" : "Notas";
    }

    private void showList() {
        editing = false;
        id = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        stage.removeAllViews();
        drawer = null;
        List<Note> notes = notes();
        selected.retainAll(ids(notes));
        if (selected.isEmpty()) selecting = false;

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(4), dp(8), dp(4));
        if (selecting) {
            top.addView(Ui.icon(this, R.drawable.ic_close, () -> { selecting = false; selected.clear(); showList(); }), dp(52), dp(52));
            TextView t = Ui.text(this, selected.size() + (selected.size() == 1 ? " seleccionada" : " seleccionadas"), 20, Look.text(), Gravity.START);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
            top.addView(Ui.icon(this, R.drawable.ic_check, () -> {
                for (Note n : notes) selected.add(n.id);
                showList();
            }), dp(52), dp(52));
        } else {
            top.addView(Ui.icon(this, R.drawable.ic_menu, this::openDrawer), dp(52), dp(52));
            TextView t = Ui.text(this, listTitle(), 21, Look.text(), Gravity.START);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setMaxLines(1);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(dp(8), 0, 0, 0);
            top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
            top.addView(Ui.icon(this, R.drawable.ic_search, () ->
                    Util.ask(this, "Buscar en las notas", query, s -> { query = s; showList(); })), dp(52), dp(52));
            top.addView(Ui.icon(this, R.drawable.ic_sort, this::sortDialog), dp(52), dp(52));
            top.addView(Ui.icon(this, R.drawable.ic_more, () -> overflow(notes)), dp(52), dp(52));
        }
        col.addView(top, new LinearLayout.LayoutParams(-1, dp(60)));
        if (!query.isEmpty() && !selecting) {
            TextView clear = Ui.text(this, "✕  Quitar búsqueda: «" + query + "»", 14, Ui.BLUE, Gravity.CENTER);
            clear.setPadding(0, dp(8), 0, dp(8));
            clear.setOnClickListener(v -> { query = ""; showList(); });
            col.addView(clear);
        }

        int per = grid ? 2 : 1;
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(0, dp(4), 0, dp(110));
        list.setAdapter(new BaseAdapter() {
            public int getCount() { return (notes.size() + per - 1) / per; }
            public Object getItem(int i) { return i; }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup parent) {
                if (per == 1) return card(notes.get(i), false);
                LinearLayout row = new LinearLayout(NotesActivity.this);
                row.setPadding(dp(6), 0, dp(6), 0);
                for (int j = 0; j < 2; j++) {
                    int k = i * 2 + j;
                    View v = k < notes.size() ? card(notes.get(k), true) : new View(NotesActivity.this);
                    row.addView(v, new LinearLayout.LayoutParams(0, -1, 1));
                }
                return row;
            }
        });
        col.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        stage.addView(col, -1, -1);

        if (notes.isEmpty()) {
            LinearLayout none = new LinearLayout(this);
            none.setOrientation(LinearLayout.VERTICAL);
            none.setGravity(Gravity.CENTER);
            ImageView ic = new ImageView(this);
            ic.setImageResource(R.drawable.ic_note);
            ic.setColorFilter(0xFF8FC8FF);
            none.addView(ic, dp(80), dp(80));
            String msg = view == TRASHED ? "No hay notas eliminadas" : view == ARCHIVE ? "No hay notas archivadas"
                    : !query.isEmpty() ? "Ninguna nota coincide" : "Tus notas se mostrarán aquí";
            TextView t = Ui.text(this, msg, 16, GREY, Gravity.CENTER);
            t.setPadding(0, dp(16), 0, dp(60));
            none.addView(t);
            stage.addView(none, new FrameLayout.LayoutParams(-1, -1));
        }

        if (selecting) {
            LinearLayout bar = new LinearLayout(this);
            bar.setGravity(Gravity.CENTER);
            bar.setBackground(Ui.round(this, Look.bar(), 32));
            if (view == TRASHED) {
                barButton(bar, "Restaurar", () -> bulk(m -> m.remove("del")));
                barButton(bar, "Eliminar", () -> Util.confirm(this, "¿Eliminar para siempre las notas seleccionadas?", () -> {
                    for (String s : selected) eraseNote(this, s);
                    selecting = false;
                    selected.clear();
                    showList();
                }));
            } else {
                barButton(bar, "📌 Fijar", () -> bulk(m -> { if (m.containsKey("pin")) m.remove("pin"); else m.setProperty("pin", "1"); }));
                barButton(bar, view == ARCHIVE ? "Desarchivar" : "Archivar", () -> bulk(m -> {
                    if (m.containsKey("arch")) m.remove("arch"); else m.setProperty("arch", "1");
                }));
                barButton(bar, "Eliminar", () -> bulk(m -> {
                    m.setProperty("del", "1");
                    m.remove("pin");
                }));
            }
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, dp(58), Gravity.BOTTOM);
            lp.setMargins(dp(14), 0, dp(14), dp(14));
            stage.addView(bar, lp);
            return;
        }

        // bottom: four quick actions and the round "+"
        LinearLayout bottom = new LinearLayout(this);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setBackground(Ui.round(this, Look.bar(), 32));
        int[] icons = {R.drawable.ic_checklist, R.drawable.ic_file, R.drawable.ic_camera, R.drawable.ic_mic};
        Runnable[] runs = {
                () -> open(null, true, false, false),
                () -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/*"), PICK_TEXT),
                () -> open(null, false, false, true),
                () -> open(null, false, true, false)};
        for (int i = 0; i < 4; i++) bar.addView(Ui.icon(this, icons[i], runs[i]), new LinearLayout.LayoutParams(0, dp(58), 1));
        bottom.addView(bar, new LinearLayout.LayoutParams(0, dp(58), 1));
        TextView fab = Ui.text(this, "+", 32, Color.WHITE, Gravity.CENTER);
        fab.setBackground(Ui.round(this, Ui.BLUE, 30));
        fab.setOnClickListener(v -> open(null, false, false, false));
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(dp(60), dp(60));
        fl.setMargins(dp(12), 0, 0, 0);
        bottom.addView(fab, fl);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        lp.setMargins(dp(14), 0, dp(14), dp(14));
        stage.addView(bottom, lp);
    }

    private static List<String> ids(List<Note> notes) {
        List<String> out = new ArrayList<>();
        for (Note n : notes) out.add(n.id);
        return out;
    }

    private void barButton(LinearLayout bar, String text, Runnable run) {
        TextView t = Ui.text(this, text, 15, Look.text(), Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setOnClickListener(v -> run.run());
        bar.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private interface MetaChange { void apply(Properties m); }

    private void bulk(MetaChange change) {
        for (String s : selected) {
            File f = new File(DIR, s + ".meta");
            Properties m = Store.read(f);
            change.apply(m);
            Store.write(f, m);
            if (m.containsKey("del") || m.containsKey("arch")) NoteAlarm.cancel(this, s);
        }
        selecting = false;
        selected.clear();
        showList();
    }

    private void sortDialog() {
        Ui.Menu m = new Ui.Menu(this);
        for (int i = 0; i < SORTS.length; i++) {
            final int k = i;
            m.add(SORTS[i], i % 2 == 0 ? R.drawable.ic_sort : R.drawable.ic_sort, sort == i, () -> {
                sort = k;
                prefs.edit().putInt("sort", k).apply();
                showList();
            });
            if (i == 1 || i == 3) m.line();
        }
        m.show();
    }

    private void overflow(List<Note> notes) {
        new Ui.Menu(this)
                .add("Disposición: " + (grid ? "cuadrícula" : "lista"), R.drawable.ic_albums, () -> {
                    grid = !grid;
                    prefs.edit().putBoolean("grid", grid).apply();
                    showList();
                })
                .add("Mostrar notas ocultas", R.drawable.ic_lock, showHidden, () -> {
                    showHidden = !showHidden;
                    prefs.edit().putBoolean("hidden", showHidden).apply();
                    showList();
                })
                .line()
                .add("Seleccionar todo", R.drawable.ic_check, () -> {
                    selecting = true;
                    for (Note n : notes) selected.add(n.id);
                    showList();
                }).show();
    }

    private int cardColor(int c) {
        return c == 0 ? Look.card() : (c & 0xFFFFFF) | (Look.light ? 0x99000000 : 0x55000000);
    }

    private View card(Note n, boolean compact) {
        LinearLayout c = new LinearLayout(this);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        boolean on = selected.contains(n.id);
        c.setBackground(Ui.round(this, on ? (Ui.BLUE & 0xFFFFFF | 0x88000000) : cardColor(n.color), 18));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(this, (n.pin ? "📌 " : "") + n.title, 17, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setMaxLines(compact ? 2 : 1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(t);
        if (!n.preview.isEmpty()) {
            TextView p = Ui.text(this, n.preview, 14, GREY, Gravity.START);
            p.setMaxLines(compact ? 4 : 3);
            p.setEllipsize(android.text.TextUtils.TruncateAt.END);
            p.setPadding(0, dp(4), 0, 0);
            words.addView(p);
        }
        StringBuilder meta2 = new StringBuilder();
        if (n.list) meta2.append("☑  ");
        if (n.photo != null) meta2.append("📷  ");
        if (n.voice != null) meta2.append("🎙  ");
        if (n.files > 0) meta2.append("📎  ");
        if (n.alarm) meta2.append("🔔  ");
        if (n.hid) meta2.append("🙈  ");
        TextView d = Ui.text(this, meta2 + DateFormat.format("d MMM yyyy, HH:mm", n.time).toString(), 12, Ui.BLUE, Gravity.START);
        d.setPadding(0, dp(8), 0, 0);
        words.addView(d);
        String labels = (n.book == null ? "" : "📓 " + n.book + "  ") + (n.tags.isEmpty() ? "" : "#" + n.tags.replace(",", " #"));
        if (!labels.trim().isEmpty()) {
            TextView l = Ui.text(this, labels.trim(), 12, GREY, Gravity.START);
            l.setPadding(0, dp(4), 0, 0);
            l.setMaxLines(1);
            l.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(l);
        }
        c.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        if (n.photo != null && !compact) {
            ImageView img = new ImageView(this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setBackground(Ui.round(this, 0xFF333333, 12));
            img.setClipToOutline(true);
            Thumbs.load(img, n.photo, n.photo.lastModified(), 200);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(64), dp(64));
            ip.setMargins(dp(12), 0, 0, 0);
            c.addView(img, ip);
        }
        c.setOnClickListener(v -> {
            if (selecting) {
                if (!selected.remove(n.id)) selected.add(n.id);
                showList();
            } else open(n.id, n.list, false, false);
        });
        c.setOnLongClickListener(v -> {
            selecting = true;
            if (!selected.remove(n.id)) selected.add(n.id);
            showList();
            return true;
        });
        FrameLayout outer = new FrameLayout(this);
        outer.setPadding(dp(compact ? 6 : 12), dp(5), dp(compact ? 6 : 12), dp(5));
        outer.addView(c, -1, -2);
        return outer;
    }

    // ---- Side panel ----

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
        TextView head = Ui.text(this, "Notas", 24, Ui.BLUE, Gravity.START);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setPadding(dp(24), dp(12), dp(24), dp(16));
        p.addView(head);
        p.addView(entry(R.drawable.ic_note, "Todas las notas", view == ALL && bookFilter == null && tagFilter == null, () -> setView(ALL, null, null)));
        p.addView(entry(R.drawable.ic_archive, "Archivo", view == ARCHIVE, () -> setView(ARCHIVE, null, null)));
        p.addView(entry(R.drawable.ic_trash, "Eliminadas", view == TRASHED, () -> setView(TRASHED, null, null)));
        p.addView(section("Libretas"));
        p.addView(entry(R.drawable.ic_folder, "Tus libretas", bookFilter != null, this::booksDialog));
        p.addView(section("Etiquetas"));
        p.addView(entry(R.drawable.ic_hash, "Etiquetas", tagFilter != null, this::tagsDialog));
        p.addView(section(""));
        p.addView(entry(R.drawable.ic_settings, "Ajustes", false, this::settingsDialog));
        p.addView(entry(R.drawable.ic_info, "Acerca de", false, () -> new Dlg(this).setTitle("Notas")
                .setMessage("Bloc de notas de Archivitos. Tus notas se guardan en este teléfono, en una carpeta oculta de la app.")
                .setPositiveButton("Cerrar", null).show()));
        sv.addView(p, -1, -2);
        overlay.addView(sv, new FrameLayout.LayoutParams(dp(290), -1, Gravity.START));
        drawer = overlay;
        stage.addView(overlay, -1, -1);
    }

    private void closeDrawer() {
        if (drawer == null) return;
        stage.removeView(drawer);
        drawer = null;
    }

    private View section(String s) {
        TextView t = Ui.text(this, s, 13, GREY, Gravity.START);
        t.setPadding(dp(24), dp(16), dp(24), dp(4));
        return t;
    }

    private View entry(int icon, String name, boolean on, Runnable run) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(dp(24), 0, dp(16), 0);
        if (on) l.setBackground(Ui.round(this, Look.active(), 28));
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(Look.text());
        l.addView(i, dp(22), dp(22));
        TextView t = Ui.text(this, name, 16, Look.text(), Gravity.START);
        t.setPadding(dp(20), 0, 0, 0);
        l.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        l.setOnClickListener(v -> { closeDrawer(); run.run(); });
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(8), dp(2), dp(8), dp(2));
        f.addView(l, -1, dp(52));
        return f;
    }

    private void setView(int v, String book, String tag) {
        view = v;
        bookFilter = book;
        tagFilter = tag;
        selecting = false;
        selected.clear();
        showList();
    }

    private void booksDialog() {
        List<String> b = books();
        List<String> items = new ArrayList<>(b);
        items.add("＋  Nueva libreta");
        if (!b.isEmpty()) items.add("🗑  Eliminar una libreta");
        new Dlg(this).setTitle("Tus libretas").setItems(items.toArray(new String[0]), (d, i) -> {
            if (i < b.size()) setView(ALL, b.get(i), null);
            else if (i == b.size()) newBook(null);
            else new Dlg(this).setTitle("Eliminar libreta").setItems(b.toArray(new String[0]), (d2, k) -> {
                List<String> left = books();
                left.remove(b.get(k));
                saveNames("_libretas.cfg", left);
                File[] all = DIR.listFiles();
                if (all != null) for (File f : all) if (f.getName().endsWith(".meta")) {
                    Properties m = Store.read(f);
                    if (b.get(k).equals(m.getProperty("book"))) { m.remove("book"); Store.write(f, m); }
                }
                if (b.get(k).equals(bookFilter)) bookFilter = null;
                showList();
            }).show();
        }).show();
    }

    private void newBook(Runnable then) {
        Util.ask(this, "Nueva libreta", "", s -> {
            List<String> b = books();
            if (!b.contains(s)) { b.add(s); saveNames("_libretas.cfg", b); }
            if (then != null) then.run();
            else setView(ALL, s, null);
        });
    }

    private void tagsDialog() {
        List<String> t = allTags();
        List<String> items = new ArrayList<>();
        for (String s : t) items.add("#" + s);
        items.add("＋  Nueva etiqueta");
        if (!t.isEmpty()) items.add("🗑  Eliminar una etiqueta");
        new Dlg(this).setTitle("Etiquetas").setItems(items.toArray(new String[0]), (d, i) -> {
            if (i < t.size()) setView(ALL, null, t.get(i));
            else if (i == t.size()) newTag(null);
            else new Dlg(this).setTitle("Eliminar etiqueta").setItems(items.subList(0, t.size()).toArray(new String[0]), (d2, k) -> {
                List<String> left = allTags();
                left.remove(t.get(k));
                saveNames("_etiquetas.cfg", left);
                File[] all = DIR.listFiles();
                if (all != null) for (File f : all) if (f.getName().endsWith(".meta")) {
                    Properties m = Store.read(f);
                    List<String> own = new ArrayList<>(Arrays.asList(m.getProperty("tags", "").split(",")));
                    if (own.remove(t.get(k))) { m.setProperty("tags", join(own)); Store.write(f, m); }
                }
                if (t.get(k).equals(tagFilter)) tagFilter = null;
                showList();
            }).show();
        }).show();
    }

    private void newTag(Runnable then) {
        Util.ask(this, "Nueva etiqueta", "", s -> {
            s = s.replace(",", " ").trim();
            if (s.isEmpty()) return;
            List<String> t = allTags();
            if (!t.contains(s)) { t.add(s); saveNames("_etiquetas.cfg", t); }
            if (then != null) then.run();
            else setView(ALL, null, s);
        });
    }

    private static String join(List<String> l) {
        StringBuilder b = new StringBuilder();
        for (String s : l) if (!s.isEmpty()) b.append(b.length() == 0 ? "" : ",").append(s);
        return b.toString();
    }

    private void settingsDialog() {
        String[] items = {"Disposición: " + (grid ? "cuadrícula" : "lista") + " (cambiar)",
                (showHidden ? "☑" : "☐") + "  Mostrar notas ocultas", "Vaciar las notas eliminadas"};
        new Dlg(this).setTitle("Ajustes").setItems(items, (d, i) -> {
            if (i == 0) { grid = !grid; prefs.edit().putBoolean("grid", grid).apply(); }
            else if (i == 1) { showHidden = !showHidden; prefs.edit().putBoolean("hidden", showHidden).apply(); }
            else { Util.confirm(this, "¿Eliminar para siempre todas las notas de «Eliminadas»?", () -> {
                for (Note n : trashedNotes()) eraseNote(this, n.id);
                showList();
            }); return; }
            showList();
        }).show();
    }

    private List<Note> trashedNotes() {
        int old = view;
        String b = bookFilter, t = tagFilter, q = query;
        view = TRASHED; bookFilter = null; tagFilter = null; query = "";
        List<Note> out = notes();
        view = old; bookFilter = b; tagFilter = t; query = q;
        return out;
    }

    // ---- Editor ----

    private void open(String noteId, boolean asList, boolean thenMic, boolean thenPhoto) {
        editing = true;
        id = noteId == null ? String.valueOf(System.currentTimeMillis()) : noteId;
        force = noteId == null;
        metaDirty = false;
        startMic = thenMic;
        startPhoto = thenPhoto;
        meta = noteId == null ? new Properties() : Store.read(part(".meta"));
        if (noteId == null && bookFilter != null) { meta.setProperty("book", bookFilter); metaDirty = true; }
        if (noteId == null && tagFilter != null) { meta.setProperty("tags", tagFilter); metaDirty = true; }
        String text = "";
        checklist = asList;
        if (noteId != null) {
            File lst = part(".lst");
            checklist = lst.exists();
            text = read(checklist ? lst : part(".txt"));
        }
        saved = noteId == null ? "" : meta.getProperty("title", "") + "\u0000" + text;
        savedList = checklist;
        buildEditor(text, noteId == null ? null : part(checklist ? ".lst" : ".txt"));
    }

    private void setMeta(String k, String v) {
        if (v == null || v.isEmpty()) meta.remove(k); else meta.setProperty(k, v);
        metaDirty = true;
    }

    private TextView emoji(String s, Runnable run) {
        TextView t = Ui.text(this, s, 20, Look.text(), Gravity.CENTER);
        t.setOnClickListener(v -> run.run());
        return t;
    }

    private void buildEditor(String text, File existing) {
        stage.removeAllViews();
        drawer = null;
        if (meta.containsKey("keep")) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(4), dp(8), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, this::close), dp(52), dp(52));
        LinearLayout chip = new LinearLayout(this);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setBackground(Ui.round(this, Look.card(), 20));
        chip.setPadding(dp(14), 0, dp(6), 0);
        TextView chipText = Ui.text(this, "📓 " + (meta.getProperty("book") == null ? "Sin libreta" : meta.getProperty("book")), 14,
                Look.text(), Gravity.START);
        chipText.setMaxLines(1);
        chipText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        chipText.setOnClickListener(v -> bookPicker());
        chip.addView(chipText, new LinearLayout.LayoutParams(0, -2, 1));
        TextView plus = Ui.text(this, "＋", 18, Look.text(), Gravity.CENTER);
        plus.setOnClickListener(v -> newBook(() -> {
            List<String> b = books();
            setMeta("book", b.isEmpty() ? null : b.get(b.size() - 1));
            refreshChip(chipText);
        }));
        chip.addView(plus, dp(34), dp(38));
        top.addView(chip, new LinearLayout.LayoutParams(0, dp(38), 1));
        TextView pin = emoji("📌", () -> {});
        pin.setAlpha(meta.containsKey("pin") ? 1f : 0.4f);
        pin.setOnClickListener(v -> {
            setMeta("pin", meta.containsKey("pin") ? null : "1");
            pin.setAlpha(meta.containsKey("pin") ? 1f : 0.4f);
        });
        top.addView(pin, dp(46), dp(48));
        TextView bell = emoji("🔔", this::alarmDialog);
        bell.setAlpha(alarmTime() > System.currentTimeMillis() ? 1f : 0.4f);
        top.addView(bell, dp(46), dp(48));
        top.addView(Ui.icon(this, R.drawable.ic_more, this::menu), dp(48), dp(48));
        col.addView(top);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        titleEt = new EditText(this);
        titleEt.setBackground(null);
        titleEt.setTextSize(22);
        titleEt.setTypeface(Typeface.DEFAULT_BOLD);
        titleEt.setTextColor(Look.text());
        titleEt.setHint("Título");
        titleEt.setHintTextColor(0xFF888888);
        titleEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        titleEt.setPadding(dp(22), dp(14), dp(22), dp(4));
        titleEt.setText(meta.getProperty("title", ""));
        inner.addView(titleEt, -1, -2);
        attach = new LinearLayout(this);
        attach.setOrientation(LinearLayout.VERTICAL);
        attach.setPadding(dp(16), dp(4), dp(16), dp(6));
        inner.addView(attach);
        holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        inner.addView(holder, new LinearLayout.LayoutParams(-1, -2));
        String stamp = existing == null ? "Nota nueva"
                : "Creada el " + DateFormat.format("MMMM d yyyy, HH:mm", Long.parseLong(id))
                + "\nModificada el " + DateFormat.format("MMMM d yyyy, HH:mm", existing.lastModified());
        TextView foot = Ui.text(this, stamp, 12, GREY, Gravity.START);
        foot.setTypeface(Typeface.defaultFromStyle(Typeface.ITALIC));
        foot.setPadding(dp(22), dp(8), dp(22), dp(20));
        inner.addView(foot);
        scroll.addView(inner, -1, -2);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        col.addView(formatBar(), new LinearLayout.LayoutParams(-1, dp(48)));
        stage.addView(col, -1, -1);

        fillContent(text);
        refreshAttach();
        if (existing == null) bodyFocus();
        if (startPhoto) { startPhoto = false; handler.postDelayed(this::photoDialog, 150); }
        if (startMic) { startMic = false; handler.postDelayed(this::toggleRecording, 150); }
    }

    private void refreshChip(TextView chip) {
        chip.setText("📓 " + (meta.getProperty("book") == null ? "Sin libreta" : meta.getProperty("book")));
    }

    private void bookPicker() {
        List<String> b = books();
        List<String> items = new ArrayList<>();
        items.add("Sin libreta");
        items.addAll(b);
        new Dlg(this).setTitle("Libreta").setItems(items.toArray(new String[0]), (d, i) -> {
            setMeta("book", i == 0 ? null : b.get(i - 1));
            buildEditorKeep();
        }).show();
    }

    /** Rebuilds the editor around what is already typed. */
    private void buildEditorKeep() {
        String t = content();
        String title = titleEt.getText().toString();
        setMeta("title", title);
        boolean wasForce = force;
        buildEditor(checklist ? t : t, part(checklist ? ".lst" : ".txt").exists() ? part(checklist ? ".lst" : ".txt") : null);
        force = wasForce;
    }

    private HorizontalScrollView formatBar() {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setBackgroundColor(Look.card());
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        String[] labels = {"B", "I", "S̶", "H#", "❝", "</>", "🔗", "🖼", "☑", "↶", "↷"};
        Runnable[] acts = {
                () -> wrap("**", "**"), () -> wrap("*", "*"), () -> wrap("~~", "~~"), () -> prefix("# "), () -> prefix("> "),
                () -> wrap("`", "`"), () -> wrap("[", "](https://)"), this::photoDialog, this::toggleList, this::undo, this::redo};
        for (int i = 0; i < labels.length; i++) {
            TextView t = Ui.text(this, labels[i], 18, Look.text(), Gravity.CENTER);
            if (i < 3) t.setTypeface(Typeface.DEFAULT_BOLD);
            final Runnable a = acts[i];
            t.setOnClickListener(v -> a.run());
            l.addView(t, new LinearLayout.LayoutParams(dp(50), -1));
        }
        hs.addView(l, -2, -1);
        return hs;
    }

    private void wrap(String left, String right) {
        if (body == null) { Util.toast(this, "Convierte la lista a texto para dar formato"); return; }
        Editable e = body.getText();
        int a = Math.max(0, Math.min(body.getSelectionStart(), body.getSelectionEnd()));
        int b = Math.max(0, Math.max(body.getSelectionStart(), body.getSelectionEnd()));
        if (a == b) {
            e.insert(a, left + right);
            body.setSelection(a + left.length());
        } else {
            e.insert(b, right);
            e.insert(a, left);
            body.setSelection(b + left.length() + right.length());
        }
        body.requestFocus();
    }

    private void prefix(String p) {
        if (body == null) { Util.toast(this, "Convierte la lista a texto para dar formato"); return; }
        Editable e = body.getText();
        int pos = Math.max(0, body.getSelectionStart());
        int start = e.toString().lastIndexOf('\n', pos - 1) + 1;
        e.insert(start, p);
        body.requestFocus();
    }

    private void watch(EditText e) {
        hist.clear();
        hist.add(e.getText().toString());
        hpos = 0;
        e.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) {
                if (applying) return;
                String t = s.toString();
                if (t.equals(hist.get(hpos))) return;
                while (hist.size() > hpos + 1) hist.remove(hist.size() - 1);
                long now = System.currentTimeMillis();
                if (now - lastEdit < 700 && hpos > 0) hist.set(hpos, t);
                else { hist.add(t); hpos++; }
                lastEdit = now;
                if (hist.size() > 200) { hist.remove(0); hpos--; }
            }
        });
    }

    private void undo() { stepHistory(-1); }
    private void redo() { stepHistory(1); }

    private void stepHistory(int by) {
        if (body == null) return;
        int n = hpos + by;
        if (n < 0 || n >= hist.size()) return;
        hpos = n;
        applying = true;
        body.setText(hist.get(hpos));
        body.setSelection(body.length());
        applying = false;
    }

    private void bodyFocus() {
        View target = titleEt;
        target.postDelayed(() -> {
            target.requestFocus();
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(target, 0);
        }, 250);
    }

    /** Fills the writing area with a plain text box, or with checkbox rows. */
    private void fillContent(String text) {
        holder.removeAllViews();
        body = null;
        rows = null;
        if (!checklist) {
            body = new EditText(this);
            body.setBackground(null);
            body.setGravity(Gravity.TOP | Gravity.START);
            body.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            body.setTextSize(17);
            body.setTextColor(Look.text());
            body.setHintTextColor(0xFF888888);
            body.setHint("¡Tomar nota!");
            body.setMinHeight(dp(220));
            body.setPadding(dp(22), dp(6), dp(22), dp(16));
            body.setText(text);
            watch(body);
            holder.addView(body, -1, -2);
            return;
        }
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        holder.addView(rows, -1, -2);
        boolean any = false;
        for (String line : text.split("\n")) {
            if (line.trim().isEmpty()) continue;
            boolean marked = line.startsWith("[ ] ") || line.startsWith("[x] ");
            addRow(marked && line.startsWith("[x]"), marked ? line.substring(4) : line, -1);
            any = true;
        }
        if (!any) addRow(false, "", -1);
        TextView add = Ui.text(this, "+  Añadir elemento", 16, Ui.BLUE, Gravity.START);
        add.setPadding(dp(22), dp(14), dp(22), dp(16));
        add.setOnClickListener(v -> { addRow(false, "", -1); focusLast(); });
        holder.addView(add, -1, -2);
    }

    private void focusLast() {
        View last = ((ViewGroup) rows.getChildAt(rows.getChildCount() - 1)).getChildAt(1);
        last.requestFocus();
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(last, 0);
    }

    private void addRow(boolean done, String text, int at) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), 0, dp(6), 0);
        CheckBox box = new CheckBox(this);
        box.setChecked(done);
        EditText et = new EditText(this);
        et.setBackground(null);
        et.setTextSize(17);
        et.setTextColor(Look.text());
        et.setHint("Elemento");
        et.setHintTextColor(0xFF888888);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        et.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        et.setText(text);
        strike(et, done);
        box.setOnCheckedChangeListener((b, on) -> strike(et, on));
        et.setOnEditorActionListener((v, action, ev) -> {
            int pos = rows.indexOfChild(row) + 1;
            addRow(false, "", pos);
            ((ViewGroup) rows.getChildAt(pos)).getChildAt(1).requestFocus();
            return true;
        });
        TextView del = Ui.text(this, "✕", 18, GREY, Gravity.CENTER);
        del.setOnClickListener(v -> {
            if (rows.getChildCount() > 1) rows.removeView(row);
            else et.setText("");
        });
        row.addView(box);
        row.addView(et, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(del, dp(40), dp(40));
        if (at < 0) rows.addView(row); else rows.addView(row, at);
    }

    private static void strike(EditText et, boolean on) {
        et.setPaintFlags(on ? et.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG
                : et.getPaintFlags() & ~Paint.STRIKE_THRU_TEXT_FLAG);
        et.setAlpha(on ? 0.5f : 1f);
    }

    /** The note body as it would be saved. */
    private String content() {
        if (!checklist) return body == null ? "" : body.getText().toString();
        StringBuilder b = new StringBuilder();
        if (rows != null) for (int i = 0; i < rows.getChildCount(); i++) {
            ViewGroup row = (ViewGroup) rows.getChildAt(i);
            String t = ((EditText) row.getChildAt(1)).getText().toString().trim().replace('\n', ' ');
            if (t.isEmpty()) continue;
            b.append(((CheckBox) row.getChildAt(0)).isChecked() ? "[x] " : "[ ] ").append(t).append('\n');
        }
        return b.toString();
    }

    private String plain() {
        String c = content();
        if (!checklist) return c;
        StringBuilder b = new StringBuilder();
        for (String line : c.split("\n")) if (line.length() > 4) b.append(line.substring(4)).append('\n');
        return b.toString().trim();
    }

    private void toggleList() {
        String t = plain();
        checklist = !checklist;
        fillContent(t);
        force = true;
    }

    // ---- Menu, colour, tags, reminder, export ----

    private void menu() {
        Ui.Menu m = new Ui.Menu(this);
        boolean trashed = meta.containsKey("del");
        if (trashed) {
            m.add("Restaurar", R.drawable.ic_restore, () -> { setMeta("del", null); persist(); showList(); Util.toast(this, "Nota restaurada"); });
            m.add("Eliminar para siempre", R.drawable.ic_trash, () -> Util.confirm(this, "¿Eliminar esta nota para siempre?", () -> {
                eraseNote(this, id);
                editing = false;
                showList();
            }));
        } else {
            m.add(checklist ? "Convertir a texto" : "Convertir a lista", R.drawable.ic_checklist, this::toggleList);
            m.add(meta.containsKey("arch") ? "Desarchivar" : "Archivar", R.drawable.ic_archive, () -> {
                boolean was = meta.containsKey("arch");
                setMeta("arch", was ? null : "1");
                if (!was) NoteAlarm.cancel(this, id);
                close();
                Util.toast(this, was ? "Nota desarchivada" : "Nota archivada");
            });
            m.add("Eliminar", R.drawable.ic_trash, () -> {
                setMeta("del", "1");
                setMeta("pin", null);
                NoteAlarm.cancel(this, id);
                close();
                Util.toast(this, "Nota movida a Eliminadas");
            });
            m.line();
            m.add("Ocultar", R.drawable.ic_lock, meta.containsKey("hid"), () -> setMeta("hid", meta.containsKey("hid") ? null : "1"));
            m.add("Pantalla siempre activa", R.drawable.ic_info, meta.containsKey("keep"), () -> {
                boolean on = !meta.containsKey("keep");
                setMeta("keep", on ? "1" : null);
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
            m.add("Cambiar color", R.drawable.ic_palette, this::colorDialog);
            m.add("Etiquetas", R.drawable.ic_hash, this::noteTagsDialog);
            m.line();
            m.add("Adjuntar archivos", R.drawable.ic_file, () -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), PICK_FILE));
            m.add(rec != null ? "Detener grabación" : "Grabar audio", R.drawable.ic_mic, this::toggleRecording);
            m.add("Hacer una foto", R.drawable.ic_camera, this::takePhoto);
        }
        m.line();
        m.add("Exportar", R.drawable.ic_download, this::export);
        m.add("Compartir", R.drawable.ic_send, this::share);
        m.add("Enviar por Bluetooth", R.drawable.ic_bluetooth, this::shareBluetooth);
        m.show();
    }

    private void colorDialog() {
        new Dlg(this).setTitle("Color de la nota").setItems(COLOR_NAMES, (d, i) -> setMeta("color", COLORS[i] == 0 ? null : String.valueOf(COLORS[i]))).show();
    }

    private void noteTagsDialog() {
        List<String> all = allTags();
        if (all.isEmpty()) {
            newTag(() -> {
                List<String> t = allTags();
                if (!t.isEmpty()) setMeta("tags", t.get(t.size() - 1));
            });
            return;
        }
        List<String> own = new ArrayList<>(Arrays.asList(meta.getProperty("tags", "").split(",")));
        boolean[] on = new boolean[all.size()];
        for (int i = 0; i < on.length; i++) on[i] = own.contains(all.get(i));
        new AlertDialog.Builder(this).setTitle("Etiquetas")
                .setMultiChoiceItems(all.toArray(new String[0]), on, (d, i, c) -> on[i] = c)
                .setPositiveButton("Aceptar", (d, w) -> {
                    List<String> out = new ArrayList<>();
                    for (int i = 0; i < on.length; i++) if (on[i]) out.add(all.get(i));
                    setMeta("tags", join(out));
                })
                .setNeutralButton("Nueva etiqueta", (d, w) -> newTag(() -> {
                    List<String> t = allTags();
                    List<String> cur = new ArrayList<>(Arrays.asList(meta.getProperty("tags", "").split(",")));
                    if (!t.isEmpty()) cur.add(t.get(t.size() - 1));
                    setMeta("tags", join(cur));
                }))
                .setNegativeButton("Cancelar", null).show();
    }

    private long alarmTime() {
        try { return Long.parseLong(meta.getProperty("alarm", "0")); } catch (NumberFormatException e) { return 0; }
    }

    private void alarmDialog() {
        if (alarmTime() > System.currentTimeMillis()) {
            String when = DateFormat.format("d MMM yyyy, HH:mm", alarmTime()).toString();
            new Ui.Menu(this).title("Recordatorio: " + when)
                    .add("Cambiar", R.drawable.ic_edit, this::pickAlarm)
                    .add("Quitar", R.drawable.ic_trash, () -> {
                        setMeta("alarm", null);
                        NoteAlarm.cancel(this, id);
                        buildEditorKeep();
                    }).show();
        } else pickAlarm();
    }

    private void pickAlarm() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 5);
        Calendar c = Calendar.getInstance();
        new DatePickerDialog(this, (v, y, m, d) -> new TimePickerDialog(this, (tv, h, min) -> {
            Calendar t = Calendar.getInstance();
            t.set(y, m, d, h, min, 0);
            if (t.getTimeInMillis() <= System.currentTimeMillis()) {
                Util.toast(this, "Elige una hora futura");
                return;
            }
            setMeta("alarm", String.valueOf(t.getTimeInMillis()));
            NoteAlarm.set(this, id, titleEt.getText().toString(), t.getTimeInMillis());
            Util.toast(this, "Recordatorio puesto");
            buildEditorKeep();
        }, 9, 0, true).show(), c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show();
    }

    private void export() {
        String t = plain();
        String title = titleEt.getText().toString().trim();
        if (t.trim().isEmpty() && title.isEmpty()) return;
        File dir = new File(Util.ROOT, "Download/Notas");
        dir.mkdirs();
        String name = (title.isEmpty() ? "Nota " + id : title).replaceAll("[\\\\/:*?\"<>|]", "_");
        File out = Util.unique(dir, name + ".txt");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(out), StandardCharsets.UTF_8)) {
            if (!title.isEmpty()) w.write(title + "\n\n");
            w.write(t);
            Util.toast(this, "Exportada a Descargas/Notas");
        } catch (IOException e) {
            Util.toast(this, "No se pudo exportar");
        }
    }

    // ---- Attachments ----

    private void refreshAttach() {
        attach.removeAllViews();
        File photo = part(".jpg");
        if (photo.exists()) {
            FrameLayout f = new FrameLayout(this);
            ImageView img = new ImageView(this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setBackground(Ui.round(this, 0xFF333333, 18));
            img.setClipToOutline(true);
            Thumbs.load(img, photo, photo.lastModified(), 900);
            f.addView(img, -1, -1);
            TextView x = Ui.text(this, "✕", 16, Color.WHITE, Gravity.CENTER);
            x.setBackground(Ui.round(this, 0x99000000, 18));
            x.setOnClickListener(v -> { photo.delete(); force = true; refreshAttach(); });
            FrameLayout.LayoutParams xp = new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.TOP | Gravity.END);
            xp.setMargins(0, dp(8), dp(8), 0);
            f.addView(x, xp);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(200));
            lp.setMargins(0, 0, 0, dp(8));
            attach.addView(f, lp);
        }
        File voice = part(".m4a");
        if (rec != null || voice.exists()) {
            LinearLayout line = new LinearLayout(this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(dp(14), dp(8), dp(8), dp(8));
            line.setBackground(Ui.round(this, Look.card(), 18));
            TextView label = Ui.text(this, "", 15, Look.text(), Gravity.START);
            if (rec != null) {
                ImageView stop = Ui.icon(this, R.drawable.ic_stop, this::toggleRecording);
                stop.setColorFilter(0xFFEF5A6F);
                line.addView(stop, dp(44), dp(44));
                label.setText("Grabando…  0:00");
                tickRecording(label);
            } else {
                TextView play = Ui.text(this, "▶", 20, Ui.BLUE, Gravity.CENTER);
                play.setOnClickListener(v -> togglePlay(play, voice));
                line.addView(play, dp(44), dp(44));
                label.setText("Nota de voz");
            }
            line.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            if (rec == null) {
                TextView del = Ui.text(this, "✕", 18, GREY, Gravity.CENTER);
                del.setOnClickListener(v -> { stopPlayer(); voice.delete(); force = true; refreshAttach(); });
                line.addView(del, dp(40), dp(40));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, 0, 0, dp(8));
            attach.addView(line, lp);
        }
        File[] files = part(".files").listFiles();
        if (files != null) for (File f : files) {
            TextView chip = Ui.text(this, "📎  " + f.getName(), 14, Look.text(), Gravity.START);
            chip.setMaxLines(1);
            chip.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            chip.setPadding(dp(14), dp(10), dp(14), dp(10));
            chip.setBackground(Ui.round(this, Look.card(), 18));
            chip.setOnClickListener(v -> new Dlg(this).setTitle(f.getName())
                    .setItems(new String[]{"Guardar en Descargas/Notas", "Quitar de la nota"}, (d, i) -> {
                        if (i == 0) {
                            File dir = new File(Util.ROOT, "Download/Notas");
                            dir.mkdirs();
                            File out = Util.unique(dir, f.getName());
                            try (InputStream in = new FileInputStream(f); OutputStream o = new FileOutputStream(out)) {
                                byte[] buf = new byte[1 << 16];
                                for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
                                Util.toast(this, "Guardado en Descargas/Notas");
                            } catch (IOException e) {
                                out.delete();
                                Util.toast(this, "No se pudo guardar");
                            }
                        } else {
                            f.delete();
                            force = true;
                            refreshAttach();
                        }
                    }).show());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, 0, 0, dp(6));
            attach.addView(chip, lp);
        }
    }

    private void tickRecording(TextView label) {
        handler.postDelayed(() -> {
            if (rec == null || !label.isAttachedToWindow()) return;
            long s = (System.currentTimeMillis() - recStart) / 1000;
            label.setText(String.format(Locale.US, "Grabando…  %d:%02d", s / 60, s % 60));
            tickRecording(label);
        }, 500);
    }

    private void togglePlay(TextView button, File voice) {
        if (player != null) {
            boolean was = player.isPlaying();
            stopPlayer();
            button.setText("▶");
            if (was) return;
        }
        try {
            player = new MediaPlayer();
            player.setDataSource(voice.getPath());
            player.prepare();
            player.setOnCompletionListener(p -> { stopPlayer(); button.setText("▶"); });
            player.start();
            button.setText("⏸");
        } catch (IOException | RuntimeException e) {
            stopPlayer();
            Util.toast(this, "No se pudo reproducir la grabación");
        }
    }

    private void stopPlayer() {
        if (player == null) return;
        try { player.release(); } catch (RuntimeException ignored) { }
        player = null;
    }

    private void toggleRecording() {
        if (rec != null) {
            stopRecording();
            refreshAttach();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, ASK_MIC);
            return;
        }
        stopPlayer();
        DIR.mkdirs();
        try { new File(Store.HOME, ".nomedia").createNewFile(); } catch (IOException ignored) { }
        MediaRecorder r = new MediaRecorder();
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC);
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            r.setAudioSamplingRate(44100);
            r.setAudioEncodingBitRate(96000);
            r.setOutputFile(part(".rec").getPath());
            r.prepare();
            r.start();
        } catch (IOException | RuntimeException e) {
            try { r.release(); } catch (RuntimeException ignored) { }
            Util.toast(this, "No se pudo iniciar la grabación");
            return;
        }
        rec = r;
        recStart = System.currentTimeMillis();
        refreshAttach();
    }

    @Override public void onRequestPermissionsResult(int request, String[] perms, int[] results) {
        if (request != ASK_MIC) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) toggleRecording();
        else Util.toast(this, "Sin permiso del micrófono no se puede grabar");
    }

    private void stopRecording() {
        if (rec == null) return;
        File tmp = part(".rec");
        boolean ok = true;
        try { rec.stop(); } catch (RuntimeException e) { ok = false; } // too short to hold audio
        try { rec.release(); } catch (RuntimeException ignored) { }
        rec = null;
        File voice = part(".m4a");
        if (ok && tmp.length() > 0) {
            voice.delete();
            if (tmp.renameTo(voice)) force = true;
        } else tmp.delete();
    }

    private void photoDialog() {
        new Ui.Menu(this).title("Añadir imagen")
                .add("Tomar foto", R.drawable.ic_camera, this::takePhoto)
                .add("Elegir de la galería", R.drawable.ic_photos, () -> startActivityForResult(
                        new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), PICK_PHOTO))
                .show();
    }

    private void takePhoto() {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, "duck_nota_" + System.currentTimeMillis() + ".jpg");
        v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        if (Build.VERSION.SDK_INT >= 29) v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/DuckTemp");
        try {
            camera = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (camera == null) throw new IllegalStateException();
            Intent shot = new Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, camera)
                    .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(shot, TAKE_PHOTO);
        } catch (RuntimeException e) {
            Util.toast(this, "No se pudo abrir la cámara");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request == TAKE_PHOTO) {
            Uri u = camera;
            camera = null;
            if (u == null) return;
            if (result == RESULT_OK) importPhoto(u);
            try { getContentResolver().delete(u, null, null); } catch (RuntimeException ignored) { }
            return;
        }
        if (result != RESULT_OK || data == null) return;
        if (request == PICK_FILE) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
            } else if (data.getData() != null) uris.add(data.getData());
            attachFiles(uris);
            return;
        }
        if (data.getData() == null) return;
        if (request == PICK_PHOTO) importPhoto(data.getData());
        else if (request == PICK_TEXT) {
            try (InputStream in = getContentResolver().openInputStream(data.getData())) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; in != null && (n = in.read(buf)) > 0; ) {
                    b.write(buf, 0, n);
                    if (b.size() > 2_000_000) break;
                }
                String text = b.toString("UTF-8");
                open(null, false, false, false);
                body.setText(text);
            } catch (IOException | RuntimeException e) {
                Util.toast(this, "No se pudo leer el archivo");
            }
        }
    }

    private void attachFiles(List<Uri> uris) {
        if (!editing || id == null) return;
        File dir = part(".files");
        dir.mkdirs();
        int bad = 0;
        for (Uri u : uris) {
            String name = "archivo";
            try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
            } catch (RuntimeException ignored) { }
            File out = Util.unique(dir, name.replace('/', '_'));
            try (InputStream in = getContentResolver().openInputStream(u); OutputStream o = new FileOutputStream(out)) {
                if (in == null) throw new IOException();
                byte[] buf = new byte[1 << 16];
                for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
            } catch (IOException | RuntimeException e) {
                out.delete();
                bad++;
            }
        }
        force = true;
        if (bad > 0) Util.toast(this, "No se pudieron adjuntar: " + bad);
        refreshAttach();
    }

    private void importPhoto(Uri u) {
        if (!editing || id == null) return;
        DIR.mkdirs();
        try { new File(Store.HOME, ".nomedia").createNewFile(); } catch (IOException ignored) { }
        File out = part(".jpg");
        try (InputStream in = getContentResolver().openInputStream(u); OutputStream o = new FileOutputStream(out)) {
            if (in == null) throw new IOException();
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
            force = true;
            refreshAttach();
        } catch (IOException | RuntimeException e) {
            out.delete();
            Util.toast(this, "No se pudo añadir la foto");
        }
    }

    // ---- Saving ----

    /** Writes the note when it changed. Returns false when the note was empty and got discarded. */
    private boolean persist() {
        if (id == null || (body == null && rows == null) || titleEt == null) return true;
        String t = content();
        String title = titleEt.getText().toString().trim();
        if (!title.equals(meta.getProperty("title", ""))) setMeta("title", title);
        boolean attached = part(".jpg").exists() || part(".m4a").exists()
                || (part(".files").list() != null && part(".files").list().length > 0);
        File txt = part(".txt"), lst = part(".lst");
        if (t.trim().isEmpty() && title.isEmpty() && !attached) {
            eraseNote(this, id);
            saved = "";
            return false;
        }
        File out = checklist ? lst : txt, other = checklist ? txt : lst;
        String key = title + "\u0000" + t;
        DIR.mkdirs();
        try { new File(Store.HOME, ".nomedia").createNewFile(); } catch (IOException ignored) { }
        if (metaDirty) {
            Store.write(part(".meta"), meta);
            metaDirty = false;
        }
        if (!force && out.exists() && key.equals(saved) && checklist == savedList) return true;
        try (Writer w = new OutputStreamWriter(new FileOutputStream(out), StandardCharsets.UTF_8)) {
            w.write(t);
            other.delete();
            saved = key;
            savedList = checklist;
            force = false;
        } catch (IOException e) {
            Util.toast(this, "No se pudo guardar la nota");
        }
        return true;
    }

    private void close() {
        stopRecording();
        stopPlayer();
        if (!persist()) Util.toast(this, "Se ha descartado la nota vacía");
        showList();
    }

    /** Writes the note as a .txt and opens the Bluetooth screen with it. */
    private void shareBluetooth() {
        String t = noteText();
        if (t == null) { Util.toast(this, "La nota está vacía"); return; }
        String title = titleEt.getText().toString().trim().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (title.isEmpty()) title = "Nota";
        if (title.length() > 60) title = title.substring(0, 60);
        File dir = new File(getCacheDir(), "bt");
        dir.mkdirs();
        File f = new File(dir, title + ".txt");
        try (java.io.OutputStream o = new java.io.FileOutputStream(f)) { o.write(t.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
        catch (java.io.IOException e) { Util.toast(this, "No se pudo preparar la nota"); return; }
        BtHub.sendFiles(this, java.util.Collections.singletonList(f));
    }

    private void share() {
        String t = noteText();
        if (t == null) return;
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t);
        startActivity(Intent.createChooser(send, "Enviar"));
    }

    private String noteText() {
        String t = plain();
        if (checklist) {
            StringBuilder b = new StringBuilder();
            for (String line : content().split("\n")) if (line.length() > 4)
                b.append(line.startsWith("[x]") ? "☑ " : "☐ ").append(line.substring(4)).append('\n');
            t = b.toString().trim();
        }
        String title = titleEt.getText().toString().trim();
        if (!title.isEmpty()) t = title + "\n\n" + t;
        return t.trim().isEmpty() ? null : t;
    }

    @Override public void onBackPressed() {
        if (drawer != null) closeDrawer();
        else if (editing) close();
        else if (selecting) { selecting = false; selected.clear(); showList(); }
        else if (view != ALL || bookFilter != null || tagFilter != null || !query.isEmpty()) {
            query = "";
            setView(ALL, null, null);
        } else super.onBackPressed();
    }
}
