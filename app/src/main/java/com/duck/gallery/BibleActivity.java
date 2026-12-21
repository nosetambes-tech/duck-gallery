package com.duck.gallery;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.SuperscriptSpan;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.widget.*;

import java.util.*;

/** Reads the Reina-Valera Bible: chapters, book chooser, search, highlights and bookmarks. */
public class BibleActivity extends Activity {
    private static final int[] HL = {0x66FFD54F, 0x6681C784, 0x6664B5F6, 0x66F48FB1};
    private static final String[] HL_NAMES = {"Amarillo", "Verde", "Azul", "Rosa"};

    private Bible bible;
    private SharedPreferences prefs;
    private int book, chapter = 1, version, textSize = 19;
    private boolean serif = true;
    private final TreeSet<Integer> sel = new TreeSet<>();
    private final Map<Integer, TextView> views = new HashMap<>();
    private LinearLayout page, verses, bar;
    private ScrollView sv;
    private TextView title, versionChip, barLabel;
    private ImageView prev, next;
    private LinearLayout selBar;
    private int pendingVerse;
    private final android.os.Handler ui = new android.os.Handler();

    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        prefs = getSharedPreferences("bible", 0);
        book = prefs.getInt("book", 42);       // starts in John
        chapter = prefs.getInt("chapter", 1);
        version = Math.min(prefs.getInt("version", 0), Bible.FILES.length - 1);
        textSize = prefs.getInt("size", 19);
        serif = prefs.getBoolean("serif", true);
        build();
        load(prefs.getInt("scroll", 0));
    }

    @Override protected void onPause() {
        super.onPause();
        prefs.edit().putInt("book", book).putInt("chapter", chapter).putInt("scroll", sv == null ? 0 : sv.getScrollY()).apply();
    }

    // ------------------------------------------------------------------ screen

    private void build() {
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        page.setBackgroundColor(Look.background());
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(4), dp(8), dp(4), dp(4));
        top.addView(Ui.icon(this, R.drawable.ic_back, this::finish), dp(48), dp(48));
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setPadding(dp(4), 0, dp(4), 0);
        title = Ui.text(this, "", 20, Look.text(), Gravity.START);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        mid.addView(title);
        versionChip = Ui.text(this, "", 12, Ui.BLUE, Gravity.START);
        mid.addView(versionChip);
        mid.setOnClickListener(v -> chooseBook());
        top.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(Ui.icon(this, R.drawable.ic_search, this::search), dp(48), dp(48));
        top.addView(Ui.icon(this, R.drawable.ic_more, this::menu), dp(48), dp(48));
        page.addView(top);
        sv = new ScrollView(this);
        verses = new LinearLayout(this);
        verses.setOrientation(LinearLayout.VERTICAL);
        verses.setPadding(0, dp(4), 0, dp(24));
        sv.addView(verses, -1, -2);
        page.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(4), dp(8), dp(8));
        prev = Ui.icon(this, R.drawable.ic_prev, () -> step(-1));
        next = Ui.icon(this, R.drawable.ic_next, () -> step(1));
        bar.addView(prev, dp(52), dp(52));
        barLabel = Ui.text(this, "", 15, Look.text(), Gravity.CENTER);
        barLabel.setTypeface(Typeface.DEFAULT_BOLD);
        barLabel.setBackground(Ui.round(this, Look.card(), 26));
        barLabel.setPadding(dp(16), dp(12), dp(16), dp(12));
        barLabel.setOnClickListener(v -> chooseBook());
        bar.addView(barLabel, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(next, dp(52), dp(52));
        page.addView(bar);
        selBar = new LinearLayout(this);
        selBar.setGravity(Gravity.CENTER);
        selBar.setPadding(dp(8), dp(8), dp(8), dp(12));
        selBar.setBackgroundColor(Look.card());
        selBar.setVisibility(View.GONE);
        page.addView(selBar);
        setContentView(page);
    }

    private void load(int scrollY) {
        title.setText("Cargando…");
        new Thread(() -> {
            try {
                Bible b = Bible.load(this, Bible.FILES[version]);
                runOnUiThread(() -> { bible = b; show(scrollY); });
            } catch (Exception e) {
                runOnUiThread(() -> title.setText("No se pudo abrir la Biblia"));
            }
        }).start();
    }

    private String ref(int b, int c, int v) { return Bible.NAMES[b] + " " + c + (v > 0 ? ":" + v : ""); }

    private void show(int scrollY) {
        if (bible == null) return;
        if (book < 0 || book >= Bible.NAMES.length) book = 0;
        if (chapter < 1 || chapter > bible.chapters(book)) chapter = 1;
        sel.clear();
        views.clear();
        updateSelBar();
        title.setText(Bible.NAMES[book] + " " + chapter);
        versionChip.setText(Bible.TITLES[version]);
        barLabel.setText("Capítulo " + chapter + " de " + bible.chapters(book));
        prev.setAlpha(book == 0 && chapter == 1 ? 0.3f : 1f);
        next.setAlpha(book == Bible.NAMES.length - 1 && chapter == bible.chapters(book) ? 0.3f : 1f);
        verses.removeAllViews();
        TextView h = Ui.text(this, Bible.NAMES[book], 30, Look.text(), Gravity.CENTER);
        h.setTypeface(serif ? Typeface.SERIF : Typeface.DEFAULT, Typeface.BOLD);
        h.setPadding(dp(20), dp(16), dp(20), 0);
        verses.addView(h);
        TextView c = Ui.text(this, "Capítulo " + chapter, 15, Ui.BLUE, Gravity.CENTER);
        c.setPadding(dp(20), dp(2), dp(20), dp(14));
        verses.addView(c);
        String[] vs = bible.text[book][chapter - 1];
        for (int i = 0; i < vs.length; i++) {
            if (vs[i].isEmpty()) continue;
            TextView t = new TextView(this);
            views.put(i + 1, t);
            style(t, i + 1);
            final int n = i + 1;
            t.setOnClickListener(v -> toggle(n));
            t.setOnLongClickListener(v -> { toggle(n); return true; });
            verses.addView(t);
        }
        final int target = pendingVerse;
        pendingVerse = 0;
        sv.post(() -> {
            TextView t = target > 0 ? views.get(target) : null;
            if (t != null) { sv.scrollTo(0, Math.max(0, t.getTop() - dp(80))); flash(t); }
            else sv.scrollTo(0, scrollY);
        });
    }

    private void flash(TextView t) {
        t.setBackgroundColor(Look.active());
        ui.postDelayed(() -> { if (views.get(verseOf(t)) == t) style(t, verseOf(t)); }, 1600);
    }

    private int verseOf(TextView t) { for (Map.Entry<Integer, TextView> e : views.entrySet()) if (e.getValue() == t) return e.getKey(); return 0; }

    private void style(TextView t, int v) {
        String s = bible.text[book][chapter - 1][v - 1];
        SpannableStringBuilder sb = new SpannableStringBuilder(v + " ");
        sb.setSpan(new SuperscriptSpan(), 0, sb.length() - 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new RelativeSizeSpan(0.7f), 0, sb.length() - 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new ForegroundColorSpan(Ui.BLUE), 0, sb.length() - 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new StyleSpan(Typeface.BOLD), 0, sb.length() - 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.append(s);
        if (marks("bm").contains(key(v))) {
            int from = sb.length();
            sb.append("  ★");
            sb.setSpan(new ForegroundColorSpan(Ui.BLUE), from, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        t.setText(sb);
        t.setTextSize(textSize);
        t.setTextColor(Look.text());
        t.setTypeface(serif ? Typeface.SERIF : Typeface.DEFAULT);
        t.setLineSpacing(0, 1.38f);
        t.setPadding(dp(20), dp(7), dp(20), dp(7));
        int hl = highlight(v);
        if (sel.contains(v)) t.setBackgroundColor(Look.active());
        else if (hl >= 0) t.setBackgroundColor(HL[hl]);
        else t.setBackground(null);
    }

    private void restyleAll() { for (Map.Entry<Integer, TextView> e : views.entrySet()) style(e.getValue(), e.getKey()); }

    private void step(int d) {
        int b = book, c = chapter + d;
        if (c < 1) { if (b == 0) return; b--; c = bible.chapters(b); }
        else if (c > bible.chapters(b)) { if (b == Bible.NAMES.length - 1) return; b++; c = 1; }
        book = b;
        chapter = c;
        show(0);
        sv.scrollTo(0, 0);
    }

    private void go(int b, int c, int v) {
        book = b;
        chapter = c;
        pendingVerse = v;
        show(0);
    }

    // ------------------------------------------------------------------ saved marks

    private String key(int v) { return book + ":" + chapter + ":" + v; }

    private Set<String> marks(String k) { return new HashSet<>(prefs.getStringSet(k, new HashSet<>())); }

    private int highlight(int v) {
        String p = key(v) + ":";
        for (String s : marks("hl")) if (s.startsWith(p)) return Integer.parseInt(s.substring(p.length()));
        return -1;
    }

    private void setHighlight(int color) {
        Set<String> m = marks("hl");
        for (int v : sel) {
            String p = key(v) + ":";
            m.removeIf(s -> s.startsWith(p));
            if (color >= 0) m.add(p + color);
        }
        prefs.edit().putStringSet("hl", m).apply();
        clearSel();
    }

    private void toggleBookmark() {
        Set<String> m = marks("bm");
        boolean all = true;
        for (int v : sel) if (!m.contains(key(v))) all = false;
        for (int v : sel) { if (all) m.remove(key(v)); else m.add(key(v)); }
        prefs.edit().putStringSet("bm", m).apply();
        Util.toast(this, all ? "Marcador quitado" : "Marcador guardado");
        clearSel();
    }

    // ------------------------------------------------------------------ selecting verses

    private void toggle(int v) {
        if (!sel.remove(v)) sel.add(v);
        TextView t = views.get(v);
        if (t != null) style(t, v);
        updateSelBar();
    }

    private void clearSel() {
        Set<Integer> old = new HashSet<>(sel);
        sel.clear();
        for (int v : old) { TextView t = views.get(v); if (t != null) style(t, v); }
        updateSelBar();
    }

    private String selectedText() {
        StringBuilder sb = new StringBuilder();
        int first = -1, last = -1;
        for (int v : sel) {
            sb.append(v).append(' ').append(bible.text[book][chapter - 1][v - 1]).append('\n');
            if (first < 0) first = v;
            last = v;
        }
        String r = Bible.NAMES[book] + " " + chapter + ":" + first + (last != first ? "-" + last : "");
        return sb.toString().trim() + "\n— " + r + " (" + Bible.TITLES[version] + ")";
    }

    private void updateSelBar() {
        selBar.removeAllViews();
        selBar.setVisibility(sel.isEmpty() ? View.GONE : View.VISIBLE);
        bar.setVisibility(sel.isEmpty() ? View.VISIBLE : View.GONE);
        if (sel.isEmpty()) return;
        addAction("Copiar", R.drawable.ic_copy, () -> {
            ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Biblia", selectedText()));
            Util.toast(this, "Copiado");
            clearSel();
        });
        addAction("Enviar", R.drawable.ic_send, () -> {
            startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, selectedText()), "Enviar"));
            clearSel();
        });
        addAction("Resaltar", R.drawable.ic_highlighter, () -> {
            Ui.Menu m = new Ui.Menu(this).title("Resaltar");
            for (int i = 0; i < HL.length; i++) { final int k = i; m.add(HL_NAMES[i], R.drawable.ic_highlighter, HL[i] | 0xFF000000, false, () -> setHighlight(k)); }
            m.line().add("Quitar resaltado", R.drawable.ic_close, () -> setHighlight(-1)).show();
        });
        addAction("Marcador", R.drawable.ic_bookmark, this::toggleBookmark);
        addAction("Cerrar", R.drawable.ic_close, this::clearSel);
    }

    private void addAction(String s, int icon, Runnable r) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(Look.text());
        l.addView(i, dp(24), dp(24));
        TextView t = Ui.text(this, s, 12, Look.text(), Gravity.CENTER);
        t.setPadding(0, dp(4), 0, 0);
        l.addView(t);
        l.setPadding(dp(4), dp(6), dp(4), dp(6));
        l.setOnClickListener(v -> r.run());
        selBar.addView(l, new LinearLayout.LayoutParams(0, -2, 1));
    }

    // ------------------------------------------------------------------ menus and pickers

    private void menu() {
        new Ui.Menu(this).title("Biblia")
                .add("Ir a un libro…", R.drawable.ic_list, this::chooseBook)
                .add("Versión: " + Bible.TITLES[version], R.drawable.ic_book, this::chooseVersion)
                .add("Mis marcadores y resaltados", R.drawable.ic_bookmark, this::myMarks)
                .line()
                .add("Letra más grande", R.drawable.ic_zoom_in, () -> resize(2))
                .add("Letra más pequeña", R.drawable.ic_zoom_out, () -> resize(-2))
                .add(serif ? "Letra sin serifa" : "Letra con serifa", R.drawable.ic_letters, () -> {
                    serif = !serif;
                    prefs.edit().putBoolean("serif", serif).apply();
                    show(sv.getScrollY());
                })
                .line()
                .add("Acerca de", R.drawable.ic_info, () -> new Dlg(this).setTitle(Bible.TITLES[version])
                        .setMessage("Texto de dominio público, guardado dentro de la app: se lee sin internet.\n\n"
                                + "La Reina-Valera es la traducción al español de Casiodoro de Reina (1569), revisada por Cipriano de Valera (1602) y por revisiones posteriores. "
                                + "Estas versiones son de 1865 y 1909.")
                        .setPositiveButton("Cerrar", null).show())
                .show();
    }

    private void resize(int d) {
        textSize = Math.max(13, Math.min(34, textSize + d));
        prefs.edit().putInt("size", textSize).apply();
        restyleAll();
    }

    private void chooseVersion() {
        new Dlg(this).setTitle("Versión").setSingleChoiceItems(Bible.TITLES, version, (d, i) -> {
            d.dismiss();
            if (i == version) return;
            version = i;
            prefs.edit().putInt("version", i).apply();
            int y = sv.getScrollY();
            load(y);
        }).setNegativeButton("Cancelar", null).show();
    }

    private Dialog full(View content) {
        Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(content);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Look.background()));
        w.setLayout(-1, -1);
        w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        return d;
    }

    private LinearLayout screen(String name, Runnable back) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, dp(28), 0, 0);
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(dp(4), 0, dp(12), 0);
        h.addView(Ui.icon(this, R.drawable.ic_back, back), dp(48), dp(48));
        TextView t = Ui.text(this, name, 20, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        h.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(h);
        return root;
    }

    private LinearLayout grid(List<String> labels, int cols, int[] marked, java.util.function.IntConsumer click) {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setPadding(dp(12), 0, dp(12), 0);
        for (int i = 0; i < labels.size(); i += cols) {
            LinearLayout row = new LinearLayout(this);
            for (int j = 0; j < cols; j++) {
                int k = i + j;
                if (k < labels.size()) {
                    boolean on = marked != null && marked[0] == k;
                    TextView t = Ui.text(this, labels.get(k), cols > 3 ? 16 : 15, on ? Color.WHITE : Look.text(), Gravity.CENTER);
                    t.setSingleLine(true);
                    t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    t.setBackground(Ui.round(this, on ? Ui.BLUE : Look.card(), 16));
                    t.setPadding(dp(4), dp(cols > 3 ? 14 : 16), dp(4), dp(cols > 3 ? 14 : 16));
                    t.setOnClickListener(v -> click.accept(k));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
                    lp.setMargins(dp(4), dp(4), dp(4), dp(4));
                    row.addView(t, lp);
                } else row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
            }
            g.addView(row);
        }
        return g;
    }

    private void chooseBook() {
        if (bible == null) return;
        Dialog[] dl = new Dialog[1];
        LinearLayout root = screen("Libros", () -> dl[0].dismiss());
        ScrollView s = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, 0, dp(24));
        String[] parts = {"Antiguo Testamento", "Nuevo Testamento"};
        int[][] range = {{0, 39}, {39, 66}};
        for (int p = 0; p < 2; p++) {
            TextView h = Ui.text(this, parts[p], 14, Ui.BLUE, Gravity.START);
            h.setTypeface(Typeface.DEFAULT_BOLD);
            h.setPadding(dp(20), dp(16), dp(20), dp(6));
            col.addView(h);
            List<String> names = new ArrayList<>();
            for (int b = range[p][0]; b < range[p][1]; b++) names.add(Bible.NAMES[b]);
            final int base = range[p][0];
            col.addView(grid(names, 3, new int[]{book - base}, i -> chooseChapter(dl[0], base + i)));
        }
        s.addView(col, -1, -2);
        root.addView(s, new LinearLayout.LayoutParams(-1, 0, 1));
        dl[0] = full(root);
        dl[0].show();
    }

    private void chooseChapter(Dialog parent, int b) {
        LinearLayout root = screen(Bible.NAMES[b], parent::dismiss);
        TextView h = Ui.text(this, "Elige el capítulo", 14, Ui.BLUE, Gravity.START);
        h.setPadding(dp(20), dp(12), dp(20), dp(6));
        root.addView(h);
        ScrollView s = new ScrollView(this);
        List<String> nums = new ArrayList<>();
        for (int c = 1; c <= bible.chapters(b); c++) nums.add(String.valueOf(c));
        LinearLayout g = grid(nums, 5, new int[]{b == book ? chapter - 1 : -1}, i -> { parent.dismiss(); go(b, i + 1, 0); });
        g.setPadding(dp(12), 0, dp(12), dp(24));
        s.addView(g, -1, -2);
        root.addView(s, new LinearLayout.LayoutParams(-1, 0, 1));
        Dialog d = full(root);
        d.show();
        parent.setOnDismissListener(x -> d.dismiss());
    }

    // ------------------------------------------------------------------ search

    private void search() {
        if (bible == null) return;
        Dialog[] dl = new Dialog[1];
        LinearLayout root = screen("Buscar", () -> dl[0].dismiss());
        EditText et = new EditText(this);
        et.setHint("Una palabra, varias palabras o una cita (Juan 3:16)");
        et.setHintTextColor(0xFF999999);
        et.setTextColor(Look.text());
        et.setSingleLine(true);
        et.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        et.setBackground(Ui.round(this, Look.card(), 24));
        et.setPadding(dp(18), dp(12), dp(18), dp(12));
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(-1, -2);
        ep.setMargins(dp(16), dp(4), dp(16), dp(8));
        root.addView(et, ep);
        TextView info = Ui.text(this, "", 13, 0xFF999999, Gravity.START);
        info.setPadding(dp(20), 0, dp(20), dp(6));
        root.addView(info);
        ScrollView s = new ScrollView(this);
        LinearLayout res = new LinearLayout(this);
        res.setOrientation(LinearLayout.VERTICAL);
        res.setPadding(dp(12), 0, dp(12), dp(24));
        s.addView(res, -1, -2);
        root.addView(s, new LinearLayout.LayoutParams(-1, 0, 1));
        final Runnable[] pending = {null};
        final int[] seq = {0};
        Runnable run = () -> {
            String q = et.getText().toString().trim();
            final int my = ++seq[0];
            if (q.length() < 2) { res.removeAllViews(); info.setText(""); return; }
            info.setText("Buscando…");
            new Thread(() -> {
                int[] r = bible.reference(q);
                List<Bible.Hit> hits = bible.search(q, 300);
                runOnUiThread(() -> {
                    if (my != seq[0]) return;
                    res.removeAllViews();
                    if (r != null) {
                        View row = hitRow(ref(r[0], r[1], r[2]), "Ir a esta cita", () -> { dl[0].dismiss(); go(r[0], r[1], r[2]); });
                        res.addView(row);
                    }
                    for (Bible.Hit h : hits) res.addView(hitRow(ref(h.book, h.chapter, h.verse), h.text, () -> { dl[0].dismiss(); go(h.book, h.chapter, h.verse); }));
                    info.setText(hits.isEmpty() ? (r == null ? "Sin resultados" : "") : hits.size() >= 300 ? "300 o más resultados; escribe más palabras para afinar" : hits.size() + (hits.size() == 1 ? " resultado" : " resultados"));
                });
            }).start();
        };
        et.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence a, int b, int c, int d) { }
            public void onTextChanged(CharSequence a, int b, int c, int d) { }
            public void afterTextChanged(Editable e) {
                if (pending[0] != null) ui.removeCallbacks(pending[0]);
                pending[0] = run;
                ui.postDelayed(run, 400);
            }
        });
        et.setOnEditorActionListener((v, a, e) -> { run.run(); return true; });
        dl[0] = full(root);
        dl[0].show();
        et.requestFocus();
        dl[0].getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private View hitRow(String ref, String text, Runnable go) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Ui.round(this, Look.card(), 16));
        l.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView r = Ui.text(this, ref, 15, Ui.BLUE, Gravity.START);
        r.setTypeface(Typeface.DEFAULT_BOLD);
        l.addView(r);
        TextView t = Ui.text(this, text, 15, Look.text(), Gravity.START);
        t.setMaxLines(3);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding(0, dp(3), 0, 0);
        l.addView(t);
        l.setOnClickListener(v -> go.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        l.setLayoutParams(lp);
        return l;
    }

    // ------------------------------------------------------------------ my marks

    private void myMarks() {
        if (bible == null) return;
        Dialog[] dl = new Dialog[1];
        LinearLayout root = screen("Mis marcadores", () -> dl[0].dismiss());
        ScrollView s = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), 0, dp(12), dp(24));
        s.addView(col, -1, -2);
        root.addView(s, new LinearLayout.LayoutParams(-1, 0, 1));
        fillMarks(col, dl);
        dl[0] = full(root);
        dl[0].show();
    }

    private void fillMarks(LinearLayout col, Dialog[] dl) {
        col.removeAllViews();
        List<String[]> all = new ArrayList<>();
        for (String s : marks("bm")) all.add(new String[]{"bm", s});
        for (String s : marks("hl")) all.add(new String[]{"hl", s});
        all.sort((a, b) -> {
            String[] x = a[1].split(":"), y = b[1].split(":");
            for (int i = 0; i < 3; i++) { int d = Integer.parseInt(x[i]) - Integer.parseInt(y[i]); if (d != 0) return d; }
            return a[0].compareTo(b[0]);
        });
        if (all.isEmpty()) {
            TextView e = Ui.text(this, "Aún no tienes marcadores ni resaltados.\nToca un versículo para seleccionarlo y elige Marcador o Resaltar.", 15, 0xFF999999, Gravity.CENTER);
            e.setPadding(dp(24), dp(60), dp(24), 0);
            col.addView(e);
            return;
        }
        for (String[] m : all) {
            String[] p = m[1].split(":");
            int b = Integer.parseInt(p[0]), c = Integer.parseInt(p[1]), v = Integer.parseInt(p[2]);
            String t = c <= bible.text[b].length && v <= bible.text[b][c - 1].length ? bible.text[b][c - 1][v - 1] : "";
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(Ui.round(this, m[0].equals("hl") ? (HL[Integer.parseInt(p[3])] & 0x00FFFFFF) | 0x44000000 : Look.card(), 16));
            row.setPadding(dp(16), dp(10), dp(6), dp(10));
            LinearLayout w = new LinearLayout(this);
            w.setOrientation(LinearLayout.VERTICAL);
            TextView r = Ui.text(this, (m[0].equals("bm") ? "★ " : "▍") + ref(b, c, v), 15, Ui.BLUE, Gravity.START);
            r.setTypeface(Typeface.DEFAULT_BOLD);
            w.addView(r);
            TextView tx = Ui.text(this, t, 14, Look.text(), Gravity.START);
            tx.setMaxLines(2);
            tx.setEllipsize(android.text.TextUtils.TruncateAt.END);
            w.addView(tx);
            row.addView(w, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(Ui.icon(this, R.drawable.ic_close, () -> {
                Set<String> set = marks(m[0]);
                set.remove(m[1]);
                prefs.edit().putStringSet(m[0], set).apply();
                fillMarks(col, dl);
                if (bible != null) show(sv.getScrollY());
            }), dp(44), dp(44));
            row.setOnClickListener(x -> { dl[0].dismiss(); go(b, c, v); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            col.addView(row, lp);
        }
    }

    @Override public void onBackPressed() {
        if (!sel.isEmpty()) clearSel(); else super.onBackPressed();
    }
}
