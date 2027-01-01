package com.duck.gallery;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.ImageSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.*;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * The Bible: swipe between chapters, tap verses to bookmark, highlight, write notes, copy, share or listen;
 * contents, search, reading plans, daily verses, history, settings and backup. Everything works offline.
 */
public class BibleActivity extends Activity implements BibleSections.Host {
    private static final int REQ_EXPORT = 41, REQ_IMPORT = 42;

    private Bible bible;
    private SharedPreferences prefs;
    private BibleData db;
    private BibleAudio audio;
    private int book = 42, chapter = 1;
    private final TreeSet<Integer> sel = new TreeSet<>();
    private final Deque<int[]> back = new ArrayDeque<>();
    private final List<TextView> vv = new ArrayList<>();
    private Map<Integer, BibleData.Mark> marks = new HashMap<>();
    private int speaking = 0;
    private boolean audioOn, repeat;
    private final SideDrawer drawer = new SideDrawer(this);
    private final Handler ui = new Handler();
    private GestureDetector swipes;

    private LinearLayout root, col, selBar, audioBar;
    private ScrollView sv;
    private TextView title, subtitle, audioLabel;
    private ImageView playBtn, repeatBtn;
    private int pendingScroll = -1;

    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        prefs = BibleUi.prefs(this);
        db = BibleData.get(this);
        migrate();
        book = prefs.getInt("book", 42);
        chapter = prefs.getInt("chapter", 1);
        pendingScroll = prefs.getInt("scroll", 0);
        try {
            bible = Bible.load(this, Bible.FILES[Math.min(prefs.getInt("version", 0), Bible.FILES.length - 1)]);
        } catch (Exception e) {
            Util.toast(this, "No se pudo abrir el texto de la Biblia");
            finish();
            return;
        }
        if (book >= 66 || chapter < 1 || chapter > bible.chapters(book)) { book = 42; chapter = 1; }
        audio = new BibleAudio(this, new BibleAudio.Listener() {
            @Override public void onVerse(int i) { speakingVerse(i + 1); }
            @Override public void onState() { updateAudioBar(); }
            @Override public void onEnd() { audioEnded(); }
        });
        swipes = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null || e2 == null || selBar.getVisibility() == View.VISIBLE) return false;
                float dx = e2.getX() - e1.getX(), dy = e2.getY() - e1.getY();
                if (Math.abs(dx) > dp(110) / Look.sens && Math.abs(dx) > Math.abs(dy) * 2.2f && Math.abs(vx) > 600 / Look.sens) {
                    if (dx < 0) step(1); else step(-1);
                    return true;
                }
                return false;
            }
        });
        build();
        show(0, true);
        handle(getIntent());
        if (!prefs.getBoolean("swipeHint", false)) {
            prefs.edit().putBoolean("swipeHint", true).apply();
            Util.toast(this, "Desliza a los lados para cambiar de capítulo");
        }
    }

    @Override protected void onNewIntent(Intent in) {
        super.onNewIntent(in);
        setIntent(in);
        handle(in);
    }

    private void handle(Intent in) {
        if (in == null) return;
        if (in.hasExtra("book")) {
            int b = in.getIntExtra("book", book), c = in.getIntExtra("chapter", 1);
            if (b >= 0 && b < 66 && c >= 1 && c <= bible.chapters(b)) go(b, c, in.getIntExtra("verse", 0));
            in.removeExtra("book");
        }
        if (in.hasExtra("plan")) {
            int p = in.getIntExtra("plan", 1);
            in.removeExtra("plan");
            BibleUi.Nav n = new BibleUi.Nav(this);
            n.open(() -> BiblePlans.list(n, (bk, ch) -> go(bk, ch, 0)));
            if (db.planState(p) != null) n.push(() -> BiblePlans.view(n, p, (bk, ch) -> go(bk, ch, 0)));
        }
    }

    /** Brings over bookmarks and highlights saved by the earlier simple reader. */
    private void migrate() {
        if (prefs.getBoolean("migrated", false)) return;
        try {
            int[] colors = {2, 4, 1, 3};
            for (String s : prefs.getStringSet("bm", new HashSet<>())) {
                String[] p = s.split(":");
                if (p.length == 3) db.setBookmark(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]), true);
            }
            for (String s : prefs.getStringSet("hl", new HashSet<>())) {
                String[] p = s.split(":");
                if (p.length == 4) db.setHighlight(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]), colors[Math.max(0, Math.min(3, Integer.parseInt(p[3])))]);
            }
        } catch (Exception ignored) { }
        prefs.edit().putBoolean("migrated", true).apply();
    }

    @Override protected void onPause() {
        super.onPause();
        if (prefs != null && sv != null) prefs.edit().putInt("book", book).putInt("chapter", chapter).putInt("scroll", sv.getScrollY()).apply();
    }

    @Override protected void onStop() {
        super.onStop();
        if (audio != null && audioOn) { audio.stop(); audioOn = false; speakingVerse(0); updateAudioBar(); }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (audio != null) audio.shutdown();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        if (swipes != null && sv != null) swipes.onTouchEvent(ev);
        return super.dispatchTouchEvent(ev);
    }

    @Override public void onBackPressed() {
        if (drawer.isOpen()) { drawer.close(); return; }
        if (!sel.isEmpty()) { clearSelection(); return; }
        if (!back.isEmpty()) {
            int[] p = back.pop();
            book = p[0];
            chapter = p[1];
            show(0, false);
            return;
        }
        super.onBackPressed();
    }

    // ------------------------------------------------------------------ screen

    private void build() {
        BibleUi.keepOn(this, prefs.getBoolean("keepOn", false));
        BibleUi.brightness(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(BibleUi.bg(this));
        int tint = BibleUi.title(this);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(BibleUi.night(this) ? 0xFF263238 : 0xFFECEFF1);
        top.setPadding(dp(2), dp(2), dp(2), dp(2));
        top.addView(BibleUi.iconBtn(this, R.drawable.ic_menu, tint, this::openDrawer), dp(48), dp(48));
        LinearLayout mid = BibleUi.column(this);
        mid.setOnClickListener(v -> contents());
        title = Ui.text(this, "", 19, tint, Gravity.START);
        title.setTypeface(Look.bold());
        title.setSingleLine(true);
        subtitle = Ui.text(this, "", 11, tint, Gravity.START);
        mid.addView(title);
        mid.addView(subtitle);
        top.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(BibleUi.iconBtn(this, R.drawable.ic_search, tint, this::search), dp(46), dp(46));
        top.addView(BibleUi.iconBtn(this, R.drawable.ic_more, tint, this::more), dp(46), dp(46));
        root.addView(top);
        sv = new ScrollView(this);
        col = BibleUi.column(this);
        col.setPadding(dp(18), dp(10), dp(18), dp(30));
        sv.addView(col, -1, -2);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        audioBar = new LinearLayout(this);
        audioBar.setGravity(Gravity.CENTER_VERTICAL);
        audioBar.setBackgroundColor(BibleUi.night(this) ? 0xFF263238 : 0xFFECEFF1);
        audioBar.setPadding(dp(14), 0, dp(4), 0);
        audioLabel = Ui.text(this, "", 14, BibleUi.text(this), Gravity.START);
        audioLabel.setSingleLine(true);
        audioBar.addView(audioLabel, new LinearLayout.LayoutParams(0, -2, 1));
        playBtn = (ImageView) BibleUi.iconBtn(this, R.drawable.ic_pause, tint, () -> { if (audio.active()) audio.pause(); else audio.resume(); });
        audioBar.addView(playBtn, dp(46), dp(46));
        repeatBtn = (ImageView) BibleUi.iconBtn(this, R.drawable.ic_repeat, tint, () -> { repeat = !repeat; updateAudioBar(); });
        audioBar.addView(repeatBtn, dp(46), dp(46));
        audioBar.addView(BibleUi.iconBtn(this, R.drawable.ic_next, tint, () -> { if (hasNext()) { step(1); startAudio(0); } }), dp(46), dp(46));
        audioBar.addView(BibleUi.iconBtn(this, R.drawable.ic_stop, tint, () -> { audio.stop(); audioOn = false; speakingVerse(0); updateAudioBar(); }), dp(46), dp(46));
        audioBar.setVisibility(View.GONE);
        root.addView(audioBar, -1, dp(48));
        selBar = new LinearLayout(this);
        selBar.setBackgroundColor(BibleUi.night(this) ? 0xFF263238 : 0xFFECEFF1);
        selBar.setVisibility(View.GONE);
        action(R.drawable.ic_bookmark, "Marcador", this::toggleBookmark);
        action(R.drawable.ic_highlighter, "Resaltar", this::highlightDialog);
        action(R.drawable.ic_note, "Nota", this::noteDialog);
        action(R.drawable.ic_copy, "Copiar", () -> { copy(); clearSelection(); });
        action(R.drawable.ic_send, "Compartir", () -> { share(); clearSelection(); });
        if (!prefs.getBoolean("hideAudio", false)) action(R.drawable.ic_volume, "Escuchar", () -> { int f = sel.first() - 1; clearSelection(); startAudio(f); });
        root.addView(selBar, -1, dp(60));
        setContentView(root);
    }

    private void action(int icon, String label, Runnable run) {
        LinearLayout l = BibleUi.column(this);
        l.setGravity(Gravity.CENTER);
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(BibleUi.title(this));
        l.addView(i, dp(24), dp(24));
        TextView t = Ui.text(this, label, 10, BibleUi.title(this), Gravity.CENTER);
        t.setSingleLine(true);
        l.addView(t);
        l.setOnClickListener(v -> run.run());
        selBar.addView(l, new LinearLayout.LayoutParams(0, -1, 1));
    }

    /** Draws the current chapter. */
    private void show(int verse, boolean restoreScroll) {
        sel.clear();
        selBar.setVisibility(View.GONE);
        db.addRecent(book, chapter);
        marks = db.chapterMarks(book, chapter);
        title.setText(Bible.NAMES[book] + " " + chapter + "  ▾");
        subtitle.setText(Bible.TITLES[Math.min(prefs.getInt("version", 0), Bible.TITLES.length - 1)]);
        col.removeAllViews();
        vv.clear();
        speaking = 0;
        TextView head = Ui.text(this, Bible.NAMES[book] + " " + chapter, 24, BibleUi.title(this), Gravity.CENTER);
        head.setTypeface(Look.bold());
        head.setPadding(0, dp(10), 0, dp(16));
        col.addView(head);
        String[] vs = bible.text[book][chapter - 1];
        for (int i = 0; i < vs.length; i++) {
            final int v = i + 1;
            TextView t = new TextView(this);
            t.setTextSize(prefs.getInt("size", 19));
            t.setTypeface(BibleUi.face(prefs.getInt("font", 0)));
            t.setLineSpacing(0, prefs.getInt("spacing", 14) / 10f);
            t.setPadding(dp(4), dp(5), dp(4), dp(5));
            t.setTextColor(BibleUi.text(this));
            t.setOnClickListener(x -> toggle(v));
            vv.add(t);
            if (vs[i].isEmpty()) { vv.set(i, t); continue; }
            paint(v);
            col.addView(t);
        }
        LinearLayout foot = new LinearLayout(this);
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(0, dp(24), 0, 0);
        if (hasPrev()) foot.addView(BibleUi.button(this, "‹ Anterior", BibleUi.card(this), BibleUi.text(this), () -> step(-1)));
        if (hasNext()) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.leftMargin = dp(12);
            foot.addView(BibleUi.button(this, "Siguiente ›", BibleUi.card(this), BibleUi.text(this), () -> step(1)), lp);
        }
        col.addView(foot);
        final int target = verse;
        final boolean restore = restoreScroll;
        sv.post(() -> {
            if (target > 0 && target <= vv.size() && vv.get(target - 1).getParent() != null) {
                sv.scrollTo(0, Math.max(0, vv.get(target - 1).getTop() - dp(70)));
                flash(target);
            } else if (restore && pendingScroll > 0) { sv.scrollTo(0, pendingScroll); pendingScroll = -1; }
            else sv.scrollTo(0, 0);
        });
    }

    private void flash(int v) {
        TextView t = vv.get(v - 1);
        t.setBackgroundColor(BibleUi.pressed(this));
        ui.postDelayed(() -> { if (!sel.contains(v) && speaking != v) t.setBackgroundColor(0); }, 1600);
    }

    private void paint(int v) {
        TextView t = vv.get(v - 1);
        String body = bible.text[book][chapter - 1][v - 1];
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append(v + " ");
        sb.setSpan(new ForegroundColorSpan(BibleUi.title(this)), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new RelativeSizeSpan(0.72f), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new StyleSpan(Typeface.BOLD), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int s = sb.length();
        sb.append(body);
        BibleData.Mark m = marks.get(v);
        if (m != null) {
            if (m.hl >= 1 && m.hl <= 8) {
                sb.setSpan(new BackgroundColorSpan(BibleUi.highlight(this, m.hl)), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(BibleUi.onHighlight(this, m.hl)), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (m.hl == 9) sb.setSpan(new UnderlineSpan(), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (m.bookmark) icon(sb, R.drawable.ic_bookmark, BibleUi.red());
            if (!m.note.isEmpty()) icon(sb, R.drawable.ic_note, Ui.BLUE);
        }
        t.setText(sb);
        t.setBackgroundColor(sel.contains(v) ? BibleUi.pressed(this) : speaking == v ? BibleUi.pressed(this) : 0);
    }

    private void icon(SpannableStringBuilder sb, int res, int color) {
        Drawable d = getResources().getDrawable(res).mutate();
        d.setColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN);
        int sz = dp(prefs.getInt("size", 19) * 0.9f);
        d.setBounds(0, 0, sz, sz);
        int at = sb.length();
        sb.append(" \u200B");
        sb.setSpan(new ImageSpan(d, ImageSpan.ALIGN_BASELINE), at + 1, at + 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    // ------------------------------------------------------------------ chapters

    private boolean hasNext() { return chapter < bible.chapters(book) || book < 65; }
    private boolean hasPrev() { return chapter > 1 || book > 0; }

    private void step(int d) {
        if (d > 0 && !hasNext() || d < 0 && !hasPrev()) return;
        if (d > 0) { if (chapter < bible.chapters(book)) chapter++; else { book++; chapter = 1; } }
        else { if (chapter > 1) chapter--; else { book--; chapter = bible.chapters(book); } }
        audioOn = audioOn && audio.active();
        audio.stop();
        show(0, false);
    }

    @Override public void go(int b, int c, int v) {
        if (b != book || c != chapter) back.push(new int[]{book, chapter});
        book = b;
        chapter = c;
        audio.stop();
        audioOn = false;
        updateAudioBar();
        show(v, false);
    }

    // ------------------------------------------------------------------ selection and verse actions

    private void toggle(int v) {
        if (!sel.remove(v)) sel.add(v);
        paint(v);
        selBar.setVisibility(sel.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void clearSelection() {
        Set<Integer> old = new TreeSet<>(sel);
        sel.clear();
        for (int v : old) paint(v);
        selBar.setVisibility(View.GONE);
    }

    private void repaintSelected() {
        marks = db.chapterMarks(book, chapter);
        Set<Integer> old = new TreeSet<>(sel);
        sel.clear();
        for (int v : old) paint(v);
        selBar.setVisibility(View.GONE);
    }

    private void toggleBookmark() {
        boolean all = true;
        for (int v : sel) { BibleData.Mark m = marks.get(v); if (m == null || !m.bookmark) all = false; }
        for (int v : sel) db.setBookmark(book, chapter, v, !all);
        Util.toast(this, all ? "Marcador quitado" : "Marcador guardado");
        repaintSelected();
    }

    private void highlightDialog() {
        final Dialog[] dlg = new Dialog[1];
        LinearLayout box = BibleUi.column(this);
        box.setPadding(dp(16), dp(8), dp(16), dp(8));
        LinearLayout row = null;
        for (int i = 1; i <= 8; i++) {
            if (i % 4 == 1) { row = new LinearLayout(this); row.setGravity(Gravity.CENTER); box.addView(row); }
            final int c = i;
            View dot = new View(this);
            dot.setBackground(Ui.round(this, BibleUi.highlight(this, i), 30));
            dot.setOnClickListener(v -> { for (int s : sel) db.setHighlight(book, chapter, s, c); dlg[0].dismiss(); repaintSelected(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(52), dp(52));
            lp.setMargins(dp(8), dp(8), dp(8), dp(8));
            row.addView(dot, lp);
        }
        TextView under = BibleUi.button(this, "Subrayar", BibleUi.card(this), BibleUi.text(this), () -> { for (int s : sel) db.setHighlight(book, chapter, s, 9); dlg[0].dismiss(); repaintSelected(); });
        TextView none = BibleUi.button(this, "Quitar resaltado", BibleUi.card(this), BibleUi.text(this), () -> { for (int s : sel) db.setHighlight(book, chapter, s, 0); dlg[0].dismiss(); repaintSelected(); });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.topMargin = dp(10);
        box.addView(under, bl);
        box.addView(none, bl);
        dlg[0] = new Dlg(this).setTitle("Resaltar").setView(box).show();
    }

    private void noteDialog() {
        if (sel.size() != 1) { Util.toast(this, "Elige un solo versículo para la nota"); return; }
        final int v = sel.first();
        BibleData.Mark m = marks.get(v);
        EditText e = new EditText(this);
        e.setText(m == null ? "" : m.note);
        e.setHint("Escribe tu nota");
        e.setMinLines(3);
        e.setGravity(Gravity.TOP);
        e.setTextColor(Look.text());
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(20), dp(6), dp(20), 0);
        f.addView(e, -1, -2);
        Dlg d = new Dlg(this).setTitle(Bible.NAMES[book] + " " + chapter + ":" + v).setView(f)
                .setPositiveButton("HECHO", (x, w) -> { db.setNote(book, chapter, v, e.getText().toString().trim()); repaintSelected(); });
        if (m != null && !m.note.isEmpty()) d.setNeutralButton("ELIMINAR", (x, w) -> BibleUi.confirm(this, "¿Realmente quieres eliminar la nota?", () -> { db.setNote(book, chapter, v, ""); repaintSelected(); }));
        d.setNegativeButton("CANCELAR", null).show();
    }

    private String reference() {
        StringBuilder sb = new StringBuilder(Bible.NAMES[book] + " " + chapter + ":");
        List<Integer> l = new ArrayList<>(sel);
        int i = 0;
        while (i < l.size()) {
            int j = i;
            while (j + 1 < l.size() && l.get(j + 1) == l.get(j) + 1) j++;
            if (i > 0) sb.append(", ");
            sb.append(l.get(i));
            if (j > i) sb.append('-').append(l.get(j));
            i = j + 1;
        }
        return sb.toString();
    }

    private String selectedText() {
        StringBuilder sb = new StringBuilder(reference() + "\n");
        for (int v : sel) sb.append(sel.size() > 1 ? v + " " : "").append(bible.text[book][chapter - 1][v - 1]).append('\n');
        return sb.toString().trim() + "\n(" + subtitle.getText() + ")";
    }

    private void copy() {
        ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Biblia", selectedText()));
        Util.toast(this, "Copiado");
    }

    private void share() {
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, selectedText()), "Compartir"));
    }

    // ------------------------------------------------------------------ audio

    private void startAudio(int from) {
        if (prefs.getBoolean("hideAudio", false)) return;
        audioOn = true;
        audio.play(bible.text[book][chapter - 1], from);
        updateAudioBar();
    }

    private void speakingVerse(int v) {
        int old = speaking;
        speaking = v;
        if (old > 0 && old <= vv.size() && vv.get(old - 1).getParent() != null) paint(old);
        if (v > 0 && v <= vv.size() && vv.get(v - 1).getParent() != null) {
            paint(v);
            TextView t = vv.get(v - 1);
            int top = t.getTop(), y = sv.getScrollY();
            if (top < y || t.getBottom() > y + sv.getHeight() - dp(40)) sv.smoothScrollTo(0, Math.max(0, top - dp(80)));
        }
    }

    private void audioEnded() {
        speakingVerse(0);
        if (!audioOn) return;
        if (repeat) { startAudio(0); return; }
        if (hasNext()) {
            if (chapter < bible.chapters(book)) chapter++; else { book++; chapter = 1; }
            show(0, false);
            startAudio(0);
        } else { audioOn = false; updateAudioBar(); }
    }

    private void updateAudioBar() {
        audioBar.setVisibility(audioOn ? View.VISIBLE : View.GONE);
        audioLabel.setText((audio.active() ? "Escuchando · " : "En pausa · ") + Bible.NAMES[book] + " " + chapter);
        playBtn.setImageResource(audio.active() ? R.drawable.ic_pause : R.drawable.ic_play);
        repeatBtn.setColorFilter(repeat ? Ui.BLUE : BibleUi.title(this));
    }

    // ------------------------------------------------------------------ menus and sections

    private void openDrawer() {
        drawer.open("Biblia", d -> {
            d.section("LECTURA");
            d.entry(R.drawable.ic_list, "Contenido", false, this::contents);
            d.entry(R.drawable.ic_search, "Buscar", false, this::search);
            d.entry(R.drawable.ic_bookmark, "Marcadores", false, () -> section(n -> BibleSections.marks(n, this, 0)));
            d.entry(R.drawable.ic_highlighter, "Resaltados", false, () -> section(n -> BibleSections.marks(n, this, 1)));
            d.entry(R.drawable.ic_note, "Notas", false, () -> section(n -> BibleSections.marks(n, this, 2)));
            d.entry(R.drawable.ic_history, "Historial", false, () -> section(n -> BibleSections.history(n, this)));
            d.section("HERRAMIENTAS");
            d.entry(R.drawable.ic_calendar, "Planes de lectura", false, () -> section(n -> BiblePlans.list(n, (b, c) -> go(b, c, 0))));
            d.entry(R.drawable.ic_heart, "Versos diarios", false, () -> section(BibleDaily::list));
            if (!prefs.getBoolean("hideAudio", false)) d.entry(R.drawable.ic_volume, "Escuchar el capítulo", false, () -> startAudio(0));
            d.entry(R.drawable.ic_settings, "Ajustes", false, () -> section(n -> BibleSections.settings(n, this, audio)));
        });
    }

    private interface Screen { View make(BibleUi.Nav n); }

    private void section(Screen s) {
        BibleUi.Nav n = new BibleUi.Nav(this);
        n.open(() -> s.make(n));
    }

    private void contents() { section(n -> BibleSections.contents(n, this)); }
    private void search() { section(n -> BibleSections.search(n, this)); }

    private void more() {
        new Ui.Menu(this).title("Biblia")
                .add("Versión", R.drawable.ic_book, this::chooseVersion)
                .add("Ajustes", R.drawable.ic_settings, () -> section(n -> BibleSections.settings(n, this, audio)))
                .show();
    }

    // ------------------------------------------------------------------ Host

    @Override public Bible bible() { return bible; }
    @Override public int book() { return book; }
    @Override public int chapter() { return chapter; }

    @Override public void changed() {
        int y = sv == null ? 0 : sv.getScrollY();
        build();
        show(0, false);
        sv.post(() -> sv.scrollTo(0, y));
        updateAudioBar();
    }

    @Override public void chooseVersion() {
        new Dlg(this).setTitle("Versión").setSingleChoiceItems(Bible.TITLES, prefs.getInt("version", 0), (d, w) -> {
            d.dismiss();
            try {
                bible = Bible.load(this, Bible.FILES[w]);
                prefs.edit().putInt("version", w).apply();
                if (chapter > bible.chapters(book)) chapter = 1;
                audio.stop();
                audioOn = false;
                changed();
            } catch (Exception e) {
                Util.toast(this, "No se pudo abrir esa versión");
            }
        }).show();
    }

    @Override public void backup(boolean export) {
        try {
            if (export) startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                    .putExtra(Intent.EXTRA_TITLE, "biblia_archivitos.json"), REQ_EXPORT);
            else startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_IMPORT);
        } catch (Exception e) {
            Util.toast(this, "No se pudo abrir el selector de archivos");
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        try {
            if (req == REQ_EXPORT) {
                try (OutputStream o = getContentResolver().openOutputStream(u)) { o.write(BibleBackup.export(this).getBytes(StandardCharsets.UTF_8)); }
                Util.toast(this, "Copia guardada");
            } else if (req == REQ_IMPORT) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                try (InputStream in = getContentResolver().openInputStream(u)) {
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) { bo.write(buf, 0, n); if (bo.size() > 30 << 20) throw new Exception("Archivo demasiado grande"); }
                }
                final String json = bo.toString("UTF-8");
                LinearLayout box = BibleUi.column(this);
                box.setPadding(dp(20), dp(6), dp(20), 0);
                CheckBox st = new CheckBox(this);
                st.setText("Cargar también los ajustes");
                st.setChecked(true);
                st.setTextColor(Look.text());
                CheckBox wipe = new CheckBox(this);
                wipe.setText("Borrar antes mis datos actuales");
                wipe.setTextColor(Look.text());
                box.addView(st);
                box.addView(wipe);
                new Dlg(this).setTitle("Importar copia").setView(box).setPositiveButton("CARGAR", (d, w) -> {
                    try {
                        String msg = BibleBackup.restore(this, json, wipe.isChecked(), st.isChecked());
                        Util.toast(this, msg);
                        changed();
                    } catch (Exception e) {
                        Util.toast(this, "No se pudo cargar: " + e.getMessage());
                    }
                }).setNegativeButton("CANCELAR", null).show();
            }
        } catch (Exception e) {
            Util.toast(this, "Error: " + e.getMessage());
        }
    }
}
