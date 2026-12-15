package com.duck.gallery;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.text.format.DateFormat;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** A simple notepad: a list of notes, and a full-screen page to write one. Saves by itself. */
public class NotesActivity extends Activity {
    static final File DIR = new File(Store.HOME, "notes");
    private static final int GREY = 0xFF999999;

    private static final class Note {
        File file;
        String title, preview;
        long time;
    }

    private FrameLayout stage;
    private EditText body;
    private File current;
    private String saved = "";
    private boolean editing;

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
        if (editing) persist();
    }

    private int dp(float v) { return Ui.dp(this, v); }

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

    private List<Note> notes() {
        List<Note> out = new ArrayList<>();
        File[] all = DIR.listFiles();
        if (all != null) for (File f : all) {
            if (!f.getName().endsWith(".txt")) continue;
            Note n = new Note();
            n.file = f;
            n.time = f.lastModified();
            String text = read(f).trim();
            int nl = text.indexOf('\n');
            n.title = nl < 0 ? text : text.substring(0, nl).trim();
            n.preview = nl < 0 ? "" : text.substring(nl + 1).trim();
            if (n.title.isEmpty()) n.title = "Sin título";
            out.add(n);
        }
        out.sort((a, b) -> Long.compare(b.time, a.time));
        return out;
    }

    // ---- List ----

    private void showList() {
        editing = false;
        current = null;
        stage.removeAllViews();
        List<Note> notes = notes();

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.addView(Ui.text(this, "Notas", 34, Look.text(), Gravity.CENTER), new LinearLayout.LayoutParams(-1, dp(160)));
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(dp(8), 0, dp(8), 0);
        actions.addView(Ui.icon(this, R.drawable.ic_back, this::finish), dp(52), dp(52));
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        actions.addView(Ui.icon(this, R.drawable.ic_add, () -> open(null)), dp(52), dp(52));
        header.addView(actions, new LinearLayout.LayoutParams(-1, dp(56)));

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(100));
        list.addHeaderView(header, null, false);
        list.setAdapter(new BaseAdapter() {
            public int getCount() { return notes.size(); }
            public Object getItem(int i) { return notes.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup parent) { return card(notes.get(i)); }
        });
        stage.addView(list, -1, -1);

        if (notes.isEmpty()) {
            TextView t = Ui.text(this, "Todavía no tienes notas.\nToca + para escribir la primera.", 15, GREY, Gravity.CENTER);
            stage.addView(t, new FrameLayout.LayoutParams(-1, -1));
        }

        TextView fab = Ui.text(this, "+", 32, Color.WHITE, Gravity.CENTER);
        fab.setBackground(Ui.round(this, Ui.BLUE, 30));
        fab.setOnClickListener(v -> open(null));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(60), dp(60), Gravity.BOTTOM | Gravity.END);
        lp.setMargins(0, 0, dp(20), dp(24));
        stage.addView(fab, lp);
    }

    private View card(Note n) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        c.setBackground(Ui.round(this, Look.card(), 18));
        TextView t = Ui.text(this, n.title, 17, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.addView(t);
        if (!n.preview.isEmpty()) {
            TextView p = Ui.text(this, n.preview, 14, GREY, Gravity.START);
            p.setMaxLines(2);
            p.setEllipsize(android.text.TextUtils.TruncateAt.END);
            p.setPadding(0, dp(4), 0, 0);
            c.addView(p);
        }
        TextView d = Ui.text(this, DateFormat.format("d MMM yyyy, HH:mm", n.time).toString(), 12, Ui.BLUE, Gravity.START);
        d.setPadding(0, dp(8), 0, 0);
        c.addView(d);
        c.setOnClickListener(v -> open(n.file));
        c.setOnLongClickListener(v -> { confirmDelete(n.file); return true; });
        FrameLayout outer = new FrameLayout(this);
        outer.setPadding(dp(12), dp(5), dp(12), dp(5));
        outer.addView(c, -1, -2);
        return outer;
    }

    private void confirmDelete(File f) {
        Util.confirm(this, "¿Eliminar esta nota?", () -> {
            f.delete();
            if (editing) showList();
            else showList();
        });
    }

    // ---- Writing ----

    private void open(File f) {
        editing = true;
        current = f;
        saved = f == null ? "" : read(f);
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
            if (current == null) { showList(); return; }
            confirmDelete(current);
        }), dp(52), dp(52));
        col.addView(top);

        TextView meta = Ui.text(this, f == null ? "Nota nueva"
                : "Editada " + DateFormat.format("d MMM yyyy, HH:mm", f.lastModified()), 12, GREY, Gravity.START);
        meta.setPadding(dp(22), dp(4), dp(22), 0);
        col.addView(meta);

        body = new EditText(this);
        body.setBackground(null);
        body.setGravity(Gravity.TOP | Gravity.START);
        body.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        body.setTextSize(18);
        body.setTextColor(Look.text());
        body.setHintTextColor(0xFF888888);
        body.setHint("Escribe tu nota…");
        body.setPadding(dp(22), dp(14), dp(22), dp(24));
        body.setText(saved);
        col.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        stage.addView(col, -1, -1);

        if (f == null) body.postDelayed(() -> {
            body.requestFocus();
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(body, 0);
        }, 200);
    }

    /** Writes the note if it changed; an empty note is discarded. */
    private void persist() {
        String t = body.getText().toString();
        if (t.trim().isEmpty()) {
            if (current != null) current.delete();
            current = null;
            saved = "";
            return;
        }
        if (t.equals(saved)) return;
        DIR.mkdirs();
        try { new File(Store.HOME, ".nomedia").createNewFile(); } catch (IOException ignored) { }
        if (current == null) current = new File(DIR, System.currentTimeMillis() + ".txt");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(current), StandardCharsets.UTF_8)) {
            w.write(t);
            saved = t;
        } catch (IOException e) {
            Util.toast(this, "No se pudo guardar la nota");
        }
    }

    private void close() {
        persist();
        showList();
    }

    private void share() {
        String t = body.getText().toString();
        if (t.trim().isEmpty()) return;
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t);
        startActivity(Intent.createChooser(send, "Enviar"));
    }

    @Override public void onBackPressed() {
        if (editing) close(); else super.onBackPressed();
    }
}
