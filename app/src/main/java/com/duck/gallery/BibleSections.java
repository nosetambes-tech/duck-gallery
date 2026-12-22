package com.duck.gallery;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.BackgroundColorSpan;
import android.text.style.UnderlineSpan;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.*;

import java.util.*;

/** Screens of the Bible: contents, search, marks, history and settings. */
final class BibleSections {
    private BibleSections() { }

    interface Host {
        Bible bible();
        int book();
        int chapter();
        void go(int book, int chapter, int verse);
        void changed();
        void backup(boolean export);
        void chooseVersion();
    }

    private static int dp(Activity a, float v) { return BibleUi.dp(a, v); }

    // ------------------------------------------------------------------ contents

    private static int tab = -1;

    private static LinearLayout grid(Activity a, int count, int selected, java.util.function.IntConsumer click) {
        LinearLayout all = BibleUi.column(a);
        int cols = 5;
        for (int i = 0; i < count; i += cols) {
            LinearLayout row = new LinearLayout(a);
            for (int j = 0; j < cols; j++) {
                int k = i + j;
                if (k >= count) { row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1)); continue; }
                TextView t = Ui.text(a, "" + (k + 1), 16, k + 1 == selected ? 0xFFFFFFFF : BibleUi.text(a), Gravity.CENTER);
                t.setBackground(BibleUi.shape(a, k + 1 == selected ? Ui.BLUE : BibleUi.card(a), 12));
                t.setOnClickListener(v -> click.accept(k + 1));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(a, 46), 1);
                lp.setMargins(dp(a, 4), dp(a, 4), dp(a, 4), dp(a, 4));
                row.addView(t, lp);
            }
            all.addView(row);
        }
        return all;
    }

    static View contents(BibleUi.Nav n, Host h) {
        Activity a = n.act;
        if (tab < 0) tab = h.book() >= 39 ? 1 : 0;
        LinearLayout root = BibleUi.column(a);
        root.addView(BibleUi.header(a, "Contenido", () -> { tab = -1; n.back(); }));
        LinearLayout tabs = new LinearLayout(a);
        String[] names = {"ANTIGUO TESTAMENTO", "NUEVO TESTAMENTO"};
        for (int i = 0; i < 2; i++) {
            final int t = i;
            TextView tv = Ui.text(a, names[i], 13, tab == i ? Ui.BLUE : BibleUi.title(a), Gravity.CENTER);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setPadding(0, dp(a, 14), 0, dp(a, 14));
            if (tab == i) tv.setBackground(BibleUi.shape(a, BibleUi.card(a), 0));
            tv.setOnClickListener(v -> { tab = t; n.refresh(); });
            tabs.addView(tv, new LinearLayout.LayoutParams(0, -2, 1));
        }
        root.addView(tabs);
        root.addView(BibleUi.line(a));
        LinearLayout body = BibleUi.column(a);
        body.addView(BibleUi.section(a, "LIBRO ACTUAL · " + Bible.NAMES[h.book()].toUpperCase(Locale.ROOT)));
        LinearLayout cur = grid(a, h.bible().chapters(h.book()), h.chapter(), c -> { tab = -1; h.go(h.book(), c, 0); n.close(); });
        cur.setPadding(dp(a, 10), 0, dp(a, 10), 0);
        body.addView(cur);
        body.addView(BibleUi.section(a, tab == 0 ? "LIBROS" : "LIBROS"));
        int from = tab == 0 ? 0 : 39, to = tab == 0 ? 39 : 66;
        for (int b = from; b < to; b++) {
            final int bk = b;
            body.addView(BibleUi.row(a, Bible.NAMES[b], h.bible().chapters(b) + " capítulos", null, () -> n.push(() -> chapterPicker(n, h, bk))));
            body.addView(BibleUi.line(a));
        }
        root.addView(BibleUi.scroll(a, body), new LinearLayout.LayoutParams(-1, 0, 1));
        return root;
    }

    private static View chapterPicker(BibleUi.Nav n, Host h, int book) {
        Activity a = n.act;
        LinearLayout root = BibleUi.column(a);
        root.addView(BibleUi.header(a, Bible.NAMES[book], n::back));
        LinearLayout g = grid(a, h.bible().chapters(book), book == h.book() ? h.chapter() : -1, c -> { tab = -1; h.go(book, c, 0); n.close(); });
        g.setPadding(dp(a, 10), dp(a, 10), dp(a, 10), dp(a, 10));
        root.addView(BibleUi.scroll(a, g), new LinearLayout.LayoutParams(-1, 0, 1));
        return root;
    }

    // ------------------------------------------------------------------ search

    private static final int PAGE = 100;

    static View search(BibleUi.Nav n, Host h) {
        Activity a = n.act;
        BibleData db = BibleData.get(a);
        LinearLayout root = BibleUi.column(a);
        root.addView(BibleUi.header(a, "Buscar", n::back));
        final int[] scope = {0};
        final boolean[] exact = {false};
        final int[] shown = {PAGE};
        EditText input = new EditText(a);
        input.setHint("Palabra, frase o cita (Juan 3:16)");
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setTextColor(BibleUi.text(a));
        input.setHintTextColor(BibleUi.title(a));
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, -2);
        il.setMargins(dp(a, 16), dp(a, 8), dp(a, 16), 0);
        root.addView(input, il);

        String[] sn = {"Todo", "AT", "NT", "Libro actual"};
        LinearLayout chips = new LinearLayout(a);
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(chips);
        hs.setPadding(dp(a, 12), dp(a, 8), dp(a, 12), 0);
        root.addView(hs);
        LinearLayout list = BibleUi.column(a);
        TextView count = Ui.text(a, "", 13, BibleUi.title(a), Gravity.START);
        count.setPadding(dp(a, 18), dp(a, 10), dp(a, 18), dp(a, 4));

        final Runnable[] run = new Runnable[1];
        final List<TextView> chipViews = new ArrayList<>();
        Runnable paint = () -> {
            for (int i = 0; i < chipViews.size(); i++) {
                boolean on = i < 4 ? scope[0] == i : (i == 4 ? !exact[0] : exact[0]);
                chipViews.get(i).setBackground(BibleUi.shape(a, on ? Ui.BLUE : BibleUi.card(a), 18));
                chipViews.get(i).setTextColor(on ? 0xFFFFFFFF : BibleUi.text(a));
            }
        };
        String[] all = {sn[0], sn[1], sn[2], sn[3], "Parcial", "Frase exacta"};
        for (int i = 0; i < all.length; i++) {
            final int idx = i;
            TextView c = Ui.text(a, all[i], 13, BibleUi.text(a), Gravity.CENTER);
            c.setPadding(dp(a, 14), dp(a, 8), dp(a, 14), dp(a, 8));
            c.setOnClickListener(v -> {
                if (idx < 4) scope[0] = idx; else exact[0] = idx == 5;
                paint.run();
                if (input.getText().length() > 0) { shown[0] = PAGE; run[0].run(); }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(a, idx == 3 ? 16 : 6);
            chips.addView(c, lp);
            chipViews.add(c);
        }
        paint.run();
        root.addView(count);
        root.addView(BibleUi.scroll(a, list), new LinearLayout.LayoutParams(-1, 0, 1));

        final Runnable history = () -> {
            list.removeAllViews();
            count.setText("");
            List<String> hs2 = db.searches(input.getText().toString().trim(), 12);
            if (hs2.isEmpty()) return;
            list.addView(BibleUi.section(a, "BÚSQUEDAS RECIENTES"));
            for (String q : hs2) list.addView(BibleUi.row(a, q, null, BibleUi.iconBtn(a, R.drawable.ic_history, BibleUi.title(a), null), () -> {
                input.setText(q);
                input.setSelection(q.length());
                shown[0] = PAGE;
                run[0].run();
            }));
            list.addView(BibleUi.row(a, "Borrar historial de búsquedas", null, null, () -> { db.clearSearches(); input.setText(input.getText()); }));
        };
        run[0] = () -> {
            String q = input.getText().toString().trim();
            list.removeAllViews();
            if (q.isEmpty()) { history.run(); return; }
            db.addSearch(q);
            int[] ref = h.bible().reference(q);
            if (ref != null) {
                String r = Bible.NAMES[ref[0]] + " " + ref[1] + (ref[2] > 0 ? ":" + ref[2] : "");
                list.addView(BibleUi.row(a, "Ir a " + r, null, BibleUi.iconBtn(a, R.drawable.ic_next, Ui.BLUE, null), () -> { h.go(ref[0], ref[1], ref[2]); n.close(); }));
                list.addView(BibleUi.line(a));
            }
            List<Bible.Hit> hits = h.bible().search(q, scope[0], exact[0], h.book(), 5000);
            int shownN = Math.min(shown[0], hits.size());
            count.setText(hits.isEmpty() ? "Sin resultados" : "Mostrando " + shownN + " de " + hits.size() + " resultados");
            String[] words = exact[0] ? new String[]{Bible.plain(q).replaceAll("\\s+", " ")} : Bible.plain(q).split("\\s+");
            for (int i = 0; i < shownN; i++) {
                Bible.Hit hit = hits.get(i);
                SpannableString s = new SpannableString(hit.text);
                String pn = Bible.plain(hit.text);
                if (pn.length() == hit.text.length()) {
                    for (String w : words) {
                        if (w.isEmpty()) continue;
                        for (int at = pn.indexOf(w); at >= 0; at = pn.indexOf(w, at + w.length()))
                            s.setSpan(new BackgroundColorSpan(BibleUi.highlight(a, 2)), at, at + w.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                }
                LinearLayout r = BibleUi.column(a);
                r.setPadding(dp(a, 18), dp(a, 12), dp(a, 18), dp(a, 12));
                TextView ref2 = Ui.text(a, Bible.NAMES[hit.book] + " " + hit.chapter + ":" + hit.verse, 14, BibleUi.red(), Gravity.START);
                ref2.setTypeface(Typeface.DEFAULT_BOLD);
                TextView body = Ui.text(a, "", 15, BibleUi.text(a), Gravity.START);
                body.setText(s);
                body.setTextColor(BibleUi.night(a) ? 0xFFBFBFBF : 0xFF444444);
                r.addView(ref2);
                r.addView(body);
                r.setOnClickListener(v -> { h.go(hit.book, hit.chapter, hit.verse); n.close(); });
                list.addView(r);
                list.addView(BibleUi.line(a));
            }
            if (shownN < hits.size()) list.addView(BibleUi.row(a, "Mostrar más resultados", null, null, () -> { shown[0] += PAGE; run[0].run(); }));
            android.view.inputmethod.InputMethodManager im = (android.view.inputmethod.InputMethodManager) a.getSystemService(Activity.INPUT_METHOD_SERVICE);
            im.hideSoftInputFromWindow(input.getWindowToken(), 0);
        };
        input.setOnEditorActionListener((v, id, ev) -> { shown[0] = PAGE; run[0].run(); return true; });
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int x, int y, int z) { }
            public void onTextChanged(CharSequence s, int x, int y, int z) { }
            public void afterTextChanged(Editable e) { if (e.length() == 0) history.run(); }
        });
        history.run();
        return root;
    }

    // ------------------------------------------------------------------ bookmarks, highlights, notes

    private static int hlFilter = 0;

    static View marks(BibleUi.Nav n, Host h, int kind) {
        Activity a = n.act;
        BibleData db = BibleData.get(a);
        String[] names = {"Marcadores", "Resaltados", "Notas"};
        LinearLayout root = BibleUi.column(a);
        root.addView(BibleUi.header(a, names[kind], n::back));
        if (kind == 1) {
            HorizontalScrollView hs = new HorizontalScrollView(a);
            hs.setHorizontalScrollBarEnabled(false);
            LinearLayout f = new LinearLayout(a);
            f.setPadding(dp(a, 12), dp(a, 8), dp(a, 12), dp(a, 8));
            f.setGravity(Gravity.CENTER_VERTICAL);
            hs.addView(f);
            for (int i = 0; i <= 9; i++) {
                final int idx = i;
                TextView c = Ui.text(a, i == 0 ? "Todos" : i == 9 ? "Subrayado" : "", 13, BibleUi.text(a), Gravity.CENTER);
                int col = i == 0 || i == 9 ? BibleUi.card(a) : BibleUi.highlight(a, i);
                GradientDrawable g = BibleUi.shape(a, col, 18);
                if (hlFilter == i) g.setStroke(dp(a, 2), Ui.BLUE);
                c.setBackground(g);
                c.setPadding(dp(a, 14), dp(a, 8), dp(a, 14), dp(a, 8));
                c.setOnClickListener(v -> { hlFilter = idx; n.refresh(); });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(i == 0 || i == 9 ? -2 : dp(a, 38), i == 0 || i == 9 ? -2 : dp(a, 34));
                lp.rightMargin = dp(a, 6);
                f.addView(c, lp);
            }
            root.addView(hs);
        }
        List<BibleData.Mark> list = db.list(kind, kind == 1 ? hlFilter : 0);
        LinearLayout body = BibleUi.column(a);
        if (list.isEmpty()) body.addView(BibleUi.empty(a, kind == 0 ? "Aún no hay marcadores.\nToca un versículo y elige «Marcador»." : kind == 1 ? "Aún no hay resaltados." : "Aún no hay notas."));
        for (BibleData.Mark m : list) {
            String text;
            try { text = h.bible().text[m.book][m.chapter - 1][m.verse - 1]; } catch (Exception e) { text = ""; }
            LinearLayout r = BibleUi.column(a);
            r.setPadding(dp(a, 18), dp(a, 12), dp(a, 6), dp(a, 12));
            LinearLayout top = new LinearLayout(a);
            top.setGravity(Gravity.CENTER_VERTICAL);
            TextView ref = Ui.text(a, Bible.NAMES[m.book] + " " + m.chapter + ":" + m.verse, 15, BibleUi.red(), Gravity.START);
            ref.setTypeface(Typeface.DEFAULT_BOLD);
            top.addView(ref, new LinearLayout.LayoutParams(0, -2, 1));
            long ts = kind == 0 ? m.bookmarkTs : kind == 1 ? m.hlTs : m.noteTs;
            TextView date = Ui.text(a, ts > 0 ? BibleUi.date(ts) : "", 12, BibleUi.title(a), Gravity.END);
            top.addView(date);
            final int fk = kind;
            top.addView(BibleUi.iconBtn(a, R.drawable.ic_trash, BibleUi.title(a), () -> BibleUi.confirm(a,
                    fk == 0 ? "¿Realmente quieres eliminar el marcador?" : fk == 1 ? "¿Realmente quieres eliminar el resaltado?" : "¿Realmente quieres eliminar la nota?", () -> {
                        if (fk == 0) db.setBookmark(m.book, m.chapter, m.verse, false);
                        else if (fk == 1) db.setHighlight(m.book, m.chapter, m.verse, 0);
                        else db.setNote(m.book, m.chapter, m.verse, "");
                        h.changed();
                        n.refresh();
                    })), dp(a, 40), dp(a, 40));
            r.addView(top);
            TextView tv = Ui.text(a, text, 15, kind == 1 && m.hl >= 1 && m.hl <= 8 ? BibleUi.onHighlight(a, m.hl) : BibleUi.text(a), Gravity.START);
            if (kind == 1 && m.hl >= 1 && m.hl <= 8) tv.setBackgroundColor(BibleUi.highlight(a, m.hl));
            if (kind == 1 && m.hl == 9) { SpannableString s = new SpannableString(text); s.setSpan(new UnderlineSpan(), 0, text.length(), 0); tv.setText(s); }
            tv.setPadding(0, dp(a, 4), dp(a, 12), 0);
            r.addView(tv);
            if (kind == 2) {
                TextView nt = Ui.text(a, m.note, 15, BibleUi.title(a), Gravity.START);
                nt.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
                nt.setPadding(0, dp(a, 6), dp(a, 12), 0);
                r.addView(nt);
            }
            r.setOnClickListener(v -> { h.go(m.book, m.chapter, m.verse); n.close(); });
            body.addView(r);
            body.addView(BibleUi.line(a));
        }
        root.addView(BibleUi.scroll(a, body), new LinearLayout.LayoutParams(-1, 0, 1));
        return root;
    }

    // ------------------------------------------------------------------ history

    static View history(BibleUi.Nav n, Host h) {
        Activity a = n.act;
        BibleData db = BibleData.get(a);
        LinearLayout root = BibleUi.column(a);
        root.addView(BibleUi.header(a, "Historial", n::back,
                BibleUi.iconBtn(a, R.drawable.ic_trash, BibleUi.title(a), () -> BibleUi.confirm(a, "¿Borrar el historial de capítulos?", () -> { db.clearRecent(); n.refresh(); }))));
        LinearLayout body = BibleUi.column(a);
        List<int[]> rec = db.recent(60);
        if (rec.isEmpty()) body.addView(BibleUi.empty(a, "Todavía no has leído capítulos."));
        for (int[] r : rec) {
            body.addView(BibleUi.row(a, Bible.NAMES[r[0]] + " " + r[1], null, null, () -> { h.go(r[0], r[1], 0); n.close(); }));
            body.addView(BibleUi.line(a));
        }
        root.addView(BibleUi.scroll(a, body), new LinearLayout.LayoutParams(-1, 0, 1));
        return root;
    }

    // ------------------------------------------------------------------ settings

    private static SeekBar seek(Activity a, LinearLayout body, String label, int min, int max, int value, java.util.function.Function<Integer, String> fmt, java.util.function.IntConsumer on) {
        TextView t = Ui.text(a, label + ": " + fmt.apply(value), 14, BibleUi.text(a), Gravity.START);
        t.setPadding(dp(a, 18), dp(a, 14), dp(a, 18), 0);
        body.addView(t);
        SeekBar s = new SeekBar(a);
        s.setMax(max - min);
        s.setProgress(value - min);
        s.setPadding(dp(a, 24), dp(a, 6), dp(a, 24), dp(a, 6));
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar b, int p, boolean user) { t.setText(label + ": " + fmt.apply(p + min)); }
            public void onStartTrackingTouch(SeekBar b) { }
            public void onStopTrackingTouch(SeekBar b) { on.accept(b.getProgress() + min); }
        });
        body.addView(s, -1, -2);
        return s;
    }

    private static CheckBox check(Activity a, LinearLayout body, String label, boolean on, java.util.function.Consumer<Boolean> change) {
        CheckBox c = new CheckBox(a);
        c.setText(label);
        c.setTextColor(BibleUi.text(a));
        c.setChecked(on);
        c.setPadding(dp(a, 8), dp(a, 6), dp(a, 8), dp(a, 6));
        c.setOnCheckedChangeListener((v, b) -> change.accept(b));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.leftMargin = dp(a, 14);
        body.addView(c, lp);
        return c;
    }

    static View settings(BibleUi.Nav n, Host h, BibleAudio audio) {
        Activity a = n.act;
        android.content.SharedPreferences p = BibleUi.prefs(a);
        LinearLayout root = BibleUi.column(a);
        root.addView(BibleUi.header(a, "Ajustes", n::back));
        LinearLayout body = BibleUi.column(a);
        body.addView(BibleUi.section(a, "LECTURA"));
        body.addView(BibleUi.row(a, "Versión", Bible.TITLES[Math.min(p.getInt("version", 0), Bible.FILES.length - 1)], null, () -> h.chooseVersion()));
        body.addView(BibleUi.line(a));
        body.addView(BibleUi.row(a, "Tipo de letra", BibleUi.FONTS[p.getInt("font", 0)], null, () ->
                new Dlg(a).setTitle("Tipo de letra").setSingleChoiceItems(BibleUi.FONTS, p.getInt("font", 0), (d, w) -> {
                    p.edit().putInt("font", w).apply();
                    d.dismiss();
                    h.changed();
                    n.refresh();
                }).show()));
        body.addView(BibleUi.line(a));
        seek(a, body, "Tamaño de letra", 12, 34, p.getInt("size", 19), v -> v + "", v -> { p.edit().putInt("size", v).apply(); h.changed(); });
        seek(a, body, "Espacio entre líneas", 10, 24, p.getInt("spacing", 14), v -> (v / 10) + "." + (v % 10), v -> { p.edit().putInt("spacing", v).apply(); h.changed(); });
        body.addView(BibleUi.section(a, "PANTALLA"));
        String[] modes = {"Como la aplicación", "Día", "Noche"};
        body.addView(BibleUi.row(a, "Modo", modes[p.getInt("mode", 0)], null, () ->
                new Dlg(a).setTitle("Modo").setSingleChoiceItems(modes, p.getInt("mode", 0), (d, w) -> {
                    p.edit().putInt("mode", w).apply();
                    d.dismiss();
                    h.changed();
                    n.refresh();
                }).show()));
        body.addView(BibleUi.line(a));
        int br = p.getInt("brightness", -1);
        check(a, body, "Brillo del sistema", br < 0, on -> { p.edit().putInt("brightness", on ? -1 : 60).apply(); h.changed(); n.refresh(); });
        if (br >= 0) seek(a, body, "Brillo", 3, 100, br, v -> v + "%", v -> { p.edit().putInt("brightness", v).apply(); h.changed(); });
        check(a, body, "Mantener la pantalla encendida", p.getBoolean("keepOn", false), on -> { p.edit().putBoolean("keepOn", on).apply(); h.changed(); });
        body.addView(BibleUi.section(a, "AUDIO"));
        check(a, body, "Ocultar el audio", p.getBoolean("hideAudio", false), on -> { p.edit().putBoolean("hideAudio", on).apply(); h.changed(); });
        body.addView(BibleUi.row(a, "Idioma de la voz", p.getString("tts_lang", "").isEmpty() ? "Español (predeterminado)" : Locale.forLanguageTag(p.getString("tts_lang", "")).getDisplayName(), null, () -> {
            List<Locale> ls = audio.locales();
            if (ls.isEmpty()) { Util.toast(a, "Aún no hay voces en español listas. Intenta de nuevo."); return; }
            String[] items = new String[ls.size()];
            for (int i = 0; i < items.length; i++) items[i] = ls.get(i).getDisplayName();
            new Dlg(a).setTitle("Idioma de la voz").setItems(items, (d, w) -> {
                p.edit().putString("tts_lang", ls.get(w).toLanguageTag()).apply();
                audio.apply();
                n.refresh();
            }).show();
        }));
        body.addView(BibleUi.line(a));
        seek(a, body, "Tono de voz", 5, 20, p.getInt("tts_pitch", 10), v -> (v / 10) + "." + (v % 10), v -> { p.edit().putInt("tts_pitch", v).apply(); audio.apply(); });
        seek(a, body, "Velocidad de voz", 5, 20, p.getInt("tts_rate", 10), v -> (v / 10) + "." + (v % 10), v -> { p.edit().putInt("tts_rate", v).apply(); audio.apply(); });
        body.addView(BibleUi.row(a, "Ajustes de voz de Android", "Instalar o cambiar voces", null, () -> {
            try { a.startActivity(new Intent("com.android.settings.TTS_SETTINGS")); } catch (Exception e) { Util.toast(a, "No se pudo abrir los ajustes de voz"); }
        }));
        body.addView(BibleUi.line(a));
        body.addView(BibleUi.section(a, "COPIA DE SEGURIDAD"));
        body.addView(BibleUi.row(a, "Exportar copia", "Marcadores, resaltados, notas, historial, planes y ajustes", null, () -> h.backup(true)));
        body.addView(BibleUi.line(a));
        body.addView(BibleUi.row(a, "Importar copia", "Cargar un archivo exportado antes", null, () -> h.backup(false)));
        body.addView(BibleUi.line(a));
        body.addView(BibleUi.row(a, "Borrar mis datos de la Biblia", "Marcadores, resaltados, notas, historial y planes", null, () ->
                BibleUi.confirm(a, "¿Borrar todos los marcadores, resaltados, notas, historial y planes?", () -> {
                    for (int pl = 1; pl <= 3; pl++) BibleAlarm.cancel(a, "plan", pl);
                    BibleData.get(a).wipe(true, true, false, true);
                    h.changed();
                    Util.toast(a, "Datos borrados");
                })));
        root.addView(BibleUi.scroll(a, body), new LinearLayout.LayoutParams(-1, 0, 1));
        return root;
    }
}
