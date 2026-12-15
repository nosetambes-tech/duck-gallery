package com.duck.gallery;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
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
import android.text.InputType;
import android.text.format.DateFormat;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Notepad: text notes and checklists, with an optional photo and voice recording.
 * A note is <id>.txt or <id>.lst (lines "[ ] item" / "[x] item"), plus <id>.jpg and <id>.m4a when attached.
 */
public class NotesActivity extends Activity {
    static final File DIR = new File(Store.HOME, "notes");
    private static final int GREY = 0xFF999999;
    private static final int PICK_TEXT = 1, PICK_PHOTO = 2, TAKE_PHOTO = 3, ASK_MIC = 4;
    private static final String[] SORTS = {"Más recientes", "Más antiguas", "Título (A-Z)"};
    private static final String[] FILTERS = {"Todas", "Listas", "Con foto", "Con voz"};

    private static final class Note {
        String id, title, preview;
        File file, photo, voice;
        long time;
        boolean list;
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout stage;

    // list state
    private String query = "";
    private int sort, filter;

    // editor state
    private boolean editing, checklist, savedList, force, startMic, startPhoto;
    private String id, saved = "";
    private EditText body;
    private LinearLayout rows, attach, holder;
    private Uri camera;
    private MediaRecorder rec;
    private long recStart;
    private MediaPlayer player;

    @Override protected void onCreate(Bundle state) {
        Look.apply(this);
        super.onCreate(state);
        stage = new FrameLayout(this);
        stage.setFitsSystemWindows(true);
        setContentView(stage);
        showList();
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
            note.file = f;
            note.list = list;
            note.time = f.lastModified();
            File photo = new File(DIR, note.id + ".jpg"), voice = new File(DIR, note.id + ".m4a");
            note.photo = photo.exists() ? photo : null;
            note.voice = voice.exists() ? voice : null;
            if (filter == 1 && !list || filter == 2 && note.photo == null || filter == 3 && note.voice == null) continue;
            String text = read(f);
            StringBuilder plain = new StringBuilder();
            if (list) {
                for (String line : text.split("\n")) {
                    if (line.length() < 4) continue;
                    plain.append(line.startsWith("[x]") ? "☑ " : "☐ ").append(line.substring(4)).append('\n');
                }
            } else plain.append(text.trim());
            String all2 = plain.toString().trim();
            if (!q.isEmpty() && !all2.toLowerCase(Locale.ROOT).contains(q)) continue;
            int nl = all2.indexOf('\n');
            note.title = nl < 0 ? all2 : all2.substring(0, nl).trim();
            note.preview = nl < 0 ? "" : all2.substring(nl + 1).trim();
            if (note.title.isEmpty()) note.title = note.photo != null ? "Nota con foto" : note.voice != null ? "Nota de voz" : "Sin título";
            out.add(note);
        }
        Comparator<Note> by = sort == 1 ? (a, b) -> Long.compare(a.time, b.time)
                : sort == 2 ? (a, b) -> a.title.compareToIgnoreCase(b.title)
                : (a, b) -> Long.compare(b.time, a.time);
        out.sort(by);
        return out;
    }

    // ---- List ----

    private void showList() {
        editing = false;
        id = null;
        stage.removeAllViews();
        List<Note> notes = notes();

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.addView(Ui.text(this, "Notas", 34, Look.text(), Gravity.CENTER), new LinearLayout.LayoutParams(-1, dp(150)));
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(dp(8), 0, dp(8), 0);
        actions.addView(Ui.icon(this, R.drawable.ic_back, this::finish), dp(52), dp(52));
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        actions.addView(Ui.icon(this, R.drawable.ic_search, () ->
                Util.ask(this, "Buscar en las notas", query, s -> { query = s; showList(); })), dp(52), dp(52));
        actions.addView(Ui.icon(this, R.drawable.ic_sort, this::sortDialog), dp(52), dp(52));
        actions.addView(Ui.icon(this, R.drawable.ic_more, this::filterDialog), dp(52), dp(52));
        header.addView(actions, new LinearLayout.LayoutParams(-1, dp(56)));
        if (!query.isEmpty() || filter != 0) {
            TextView clear = Ui.text(this, "✕  Quitar filtros" + (query.isEmpty() ? "" : " · «" + query + "»")
                    + (filter == 0 ? "" : " · " + FILTERS[filter]), 14, Ui.BLUE, Gravity.CENTER);
            clear.setPadding(0, dp(10), 0, dp(10));
            clear.setOnClickListener(v -> { query = ""; filter = 0; showList(); });
            header.addView(clear);
        }

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(110));
        list.addHeaderView(header, null, false);
        list.setAdapter(new BaseAdapter() {
            public int getCount() { return notes.size(); }
            public Object getItem(int i) { return notes.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup parent) { return card(notes.get(i)); }
        });
        stage.addView(list, -1, -1);

        if (notes.isEmpty()) {
            boolean filtered = !query.isEmpty() || filter != 0;
            TextView t = Ui.text(this, filtered ? "Ninguna nota coincide" : "Tus notas se mostrarán aquí", 16, GREY, Gravity.CENTER);
            stage.addView(t, new FrameLayout.LayoutParams(-1, -1));
        }

        // bottom: four quick actions and the round "+"
        LinearLayout bottom = new LinearLayout(this);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setBackground(Ui.round(this, Look.bar(), 32));
        bar.addView(Ui.icon(this, R.drawable.ic_checklist, () -> open(null, true, false, false)), 0, dp(58));
        bar.addView(Ui.icon(this, R.drawable.ic_file, () -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/*");
            startActivityForResult(pick, PICK_TEXT);
        }), 0, dp(58));
        bar.addView(Ui.icon(this, R.drawable.ic_camera, () -> open(null, false, false, true)), 0, dp(58));
        bar.addView(Ui.icon(this, R.drawable.ic_mic, () -> open(null, false, true, false)), 0, dp(58));
        for (int i = 0; i < bar.getChildCount(); i++) bar.getChildAt(i).setLayoutParams(new LinearLayout.LayoutParams(0, dp(58), 1));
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

    private void sortDialog() {
        new AlertDialog.Builder(this).setTitle("Ordenar por").setSingleChoiceItems(SORTS, sort, (d, i) -> {
            sort = i;
            d.dismiss();
            showList();
        }).show();
    }

    private void filterDialog() {
        new AlertDialog.Builder(this).setTitle("Mostrar").setSingleChoiceItems(FILTERS, filter, (d, i) -> {
            filter = i;
            d.dismiss();
            showList();
        }).show();
    }

    private View card(Note n) {
        LinearLayout c = new LinearLayout(this);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        c.setBackground(Ui.round(this, Look.card(), 18));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(this, n.title, 17, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(t);
        if (!n.preview.isEmpty()) {
            TextView p = Ui.text(this, n.preview, 14, GREY, Gravity.START);
            p.setMaxLines(3);
            p.setEllipsize(android.text.TextUtils.TruncateAt.END);
            p.setPadding(0, dp(4), 0, 0);
            words.addView(p);
        }
        String badges = (n.list ? "☑ Lista   " : "") + (n.photo != null ? "📷   " : "") + (n.voice != null ? "🎙   " : "");
        TextView d = Ui.text(this, badges + DateFormat.format("d MMM yyyy, HH:mm", n.time), 12, Ui.BLUE, Gravity.START);
        d.setPadding(0, dp(8), 0, 0);
        words.addView(d);
        c.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        if (n.photo != null) {
            ImageView img = new ImageView(this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setBackground(Ui.round(this, 0xFF333333, 12));
            img.setClipToOutline(true);
            Thumbs.load(img, n.photo, n.photo.lastModified(), 200);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(64), dp(64));
            ip.setMargins(dp(12), 0, 0, 0);
            c.addView(img, ip);
        }
        c.setOnClickListener(v -> open(n.id, n.list, false, false));
        c.setOnLongClickListener(v -> { confirmDelete(n.id); return true; });
        FrameLayout outer = new FrameLayout(this);
        outer.setPadding(dp(12), dp(5), dp(12), dp(5));
        outer.addView(c, -1, -2);
        return outer;
    }

    private void confirmDelete(String noteId) {
        Util.confirm(this, "¿Eliminar esta nota con sus adjuntos?", () -> {
            for (String ext : new String[]{".txt", ".lst", ".jpg", ".m4a"}) new File(DIR, noteId + ext).delete();
            editing = false;
            showList();
        });
    }

    // ---- Editor ----

    private void open(String noteId, boolean asList, boolean thenMic, boolean thenPhoto) {
        editing = true;
        id = noteId == null ? String.valueOf(System.currentTimeMillis()) : noteId;
        force = noteId == null;
        startMic = thenMic;
        startPhoto = thenPhoto;
        String text = "";
        checklist = asList;
        if (noteId != null) {
            File lst = part(".lst");
            checklist = lst.exists();
            text = read(checklist ? lst : part(".txt"));
        }
        saved = noteId == null ? "" : text;
        savedList = checklist;
        buildEditor(text, noteId == null ? null : part(checklist ? ".lst" : ".txt"));
    }

    private void buildEditor(String text, File existing) {
        stage.removeAllViews();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(4), dp(8), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, this::close), dp(52), dp(52));
        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        top.addView(Ui.icon(this, R.drawable.ic_send, this::share), dp(52), dp(52));
        top.addView(Ui.icon(this, R.drawable.ic_trash, () -> {
            if (!part(".txt").exists() && !part(".lst").exists()) { discard(); return; }
            confirmDelete(id);
        }), dp(52), dp(52));
        col.addView(top);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        TextView meta = Ui.text(this, existing == null ? "Nota nueva"
                : "Editada " + DateFormat.format("d MMM yyyy, HH:mm", existing.lastModified()), 12, GREY, Gravity.START);
        meta.setPadding(dp(22), dp(4), dp(22), dp(6));
        inner.addView(meta);
        attach = new LinearLayout(this);
        attach.setOrientation(LinearLayout.VERTICAL);
        attach.setPadding(dp(16), 0, dp(16), dp(6));
        inner.addView(attach);
        holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        inner.addView(holder, new LinearLayout.LayoutParams(-1, -2));
        scroll.addView(inner, -1, -2);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout tools = new LinearLayout(this);
        tools.setGravity(Gravity.CENTER);
        tools.setBackground(Ui.round(this, Look.bar(), 30));
        tools.addView(Ui.icon(this, R.drawable.ic_checklist, this::toggleList), new LinearLayout.LayoutParams(0, dp(54), 1));
        tools.addView(Ui.icon(this, R.drawable.ic_camera, this::photoDialog), new LinearLayout.LayoutParams(0, dp(54), 1));
        tools.addView(Ui.icon(this, R.drawable.ic_mic, this::toggleRecording), new LinearLayout.LayoutParams(0, dp(54), 1));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, dp(54));
        tp.setMargins(dp(40), dp(4), dp(40), dp(10));
        col.addView(tools, tp);
        stage.addView(col, -1, -1);

        fillContent(text);
        refreshAttach();
        if (existing == null) body_focus();
        if (startPhoto) { startPhoto = false; handler.postDelayed(this::photoDialog, 150); }
        if (startMic) { startMic = false; handler.postDelayed(this::toggleRecording, 150); }
    }

    private void body_focus() {
        View target = checklist && rows != null && rows.getChildCount() > 0
                ? ((ViewGroup) rows.getChildAt(0)).getChildAt(1) : body;
        if (target == null) return;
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
            body.setTextSize(18);
            body.setTextColor(Look.text());
            body.setHintTextColor(0xFF888888);
            body.setHint("Escribe tu nota…");
            body.setMinHeight(dp(260));
            body.setPadding(dp(22), dp(10), dp(22), dp(24));
            body.setText(text);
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
        add.setPadding(dp(22), dp(14), dp(22), dp(24));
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

    /** The note as it would be saved. */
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
        if (checklist) {
            checklist = false;
            fillContent(t);
        } else {
            checklist = true;
            fillContent(t);
        }
        force = true;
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
            f.addView(x, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.TOP | Gravity.END));
            ((FrameLayout.LayoutParams) x.getLayoutParams()).setMargins(0, dp(8), dp(8), 0);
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
            attach.addView(line, new LinearLayout.LayoutParams(-1, -2));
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
        new AlertDialog.Builder(this).setItems(new String[]{"Tomar foto", "Elegir de la galería"}, (d, i) -> {
            if (i == 1) {
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("image/*"), PICK_PHOTO);
                return;
            }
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
        }).show();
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
        if (result != RESULT_OK || data == null || data.getData() == null) return;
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

    /** Writes the note when it changed; a note with nothing in it is discarded. */
    private void persist() {
        if (id == null || (body == null && rows == null)) return;
        String t = content();
        boolean attached = part(".jpg").exists() || part(".m4a").exists();
        File txt = part(".txt"), lst = part(".lst");
        if (t.trim().isEmpty() && !attached) {
            txt.delete();
            lst.delete();
            saved = "";
            return;
        }
        File out = checklist ? lst : txt, other = checklist ? txt : lst;
        if (!force && out.exists() && t.equals(saved) && checklist == savedList) return;
        DIR.mkdirs();
        try { new File(Store.HOME, ".nomedia").createNewFile(); } catch (IOException ignored) { }
        try (Writer w = new OutputStreamWriter(new FileOutputStream(out), StandardCharsets.UTF_8)) {
            w.write(t);
            other.delete();
            saved = t;
            savedList = checklist;
            force = false;
        } catch (IOException e) {
            Util.toast(this, "No se pudo guardar la nota");
        }
    }

    private void discard() {
        stopRecording();
        for (String ext : new String[]{".txt", ".lst", ".jpg", ".m4a", ".rec"}) part(ext).delete();
        body = null;
        rows = null;
        showList();
    }

    private void close() {
        stopRecording();
        stopPlayer();
        persist();
        showList();
    }

    private void share() {
        String t = plain();
        if (checklist) {
            StringBuilder b = new StringBuilder();
            for (String line : content().split("\n")) if (line.length() > 4)
                b.append(line.startsWith("[x]") ? "☑ " : "☐ ").append(line.substring(4)).append('\n');
            t = b.toString().trim();
        }
        if (t.trim().isEmpty()) return;
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t);
        startActivity(Intent.createChooser(send, "Enviar"));
    }

    @Override public void onBackPressed() {
        if (editing) close(); else super.onBackPressed();
    }
}
