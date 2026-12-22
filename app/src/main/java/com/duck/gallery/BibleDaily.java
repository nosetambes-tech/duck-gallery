package com.duck.gallery;

import android.app.Activity;
import android.app.TimePickerDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.util.*;

/** Daily verse collections: a verse of the day taken from the books each collection holds. */
final class BibleDaily {
    private BibleDaily() { }

    static int[] parse(String s) {
        String[] p = s.split(":");
        if (p.length != 3) return null;
        try { return new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])}; } catch (NumberFormatException e) { return null; }
    }

    static String ref(int[] r) { return Bible.NAMES[r[0]] + " " + r[1] + ":" + r[2]; }

    /** {reference, text} of today's verse, choosing and saving a new one when the day changed (or force). */
    static String[] pick(Context c, BibleData.Daily d) { return pick(c, d, false); }

    static String[] pick(Context c, BibleData.Daily d, boolean force) {
        try {
            Bible b = Bible.load(c, Bible.FILES[Math.min(BibleUi.prefs(c).getInt("version", 0), Bible.FILES.length - 1)]);
            long today = BibleUi.today();
            int[] r = parse(d.verse);
            if (force || r == null || d.day != today || !valid(b, r)) {
                List<Integer> books = d.books.isEmpty() ? Collections.singletonList(0) : d.books;
                int total = 0;
                for (int bk : books) for (String[] ch : b.text[bk]) total += ch.length;
                Random rnd = force ? new Random() : new Random(today * 31 + d.id);
                for (int tries = 0; tries < 40; tries++) {
                    int k = rnd.nextInt(Math.max(1, total));
                    r = null;
                    for (int bk : books) {
                        for (int ch = 0; ch < b.text[bk].length && r == null; ch++) {
                            if (k < b.text[bk][ch].length) r = new int[]{bk, ch + 1, k + 1}; else k -= b.text[bk][ch].length;
                        }
                        if (r != null) break;
                    }
                    if (r != null && valid(b, r)) break;
                }
                if (r == null) return null;
                d.verse = r[0] + ":" + r[1] + ":" + r[2];
                d.day = today;
                BibleData.get(c).saveDaily(d);
            }
            return new String[]{ref(r), b.text[r[0]][r[1] - 1][r[2] - 1]};
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean valid(Bible b, int[] r) {
        return r[0] >= 0 && r[0] < b.text.length && r[1] >= 1 && r[1] <= b.text[r[0]].length
                && r[2] >= 1 && r[2] <= b.text[r[0]][r[1] - 1].length && !b.text[r[0]][r[1] - 1][r[2] - 1].isEmpty();
    }

    static void copy(Activity a, String s) {
        ((ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("verso", s));
        Util.toast(a, "Copiado");
    }

    static void share(Activity a, String s) {
        a.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, s), "Compartir"));
    }

    // ------------------------------------------------------------------ screens

    static View list(BibleUi.Nav n) {
        Activity a = n.act;
        BibleData db = BibleData.get(a);
        LinearLayout root = BibleUi.column(a);
        root.addView(BibleUi.header(a, "Versos diarios", n::back,
                BibleUi.iconBtn(a, R.drawable.ic_add, BibleUi.title(a), () -> n.push(() -> editor(n, new BibleData.Daily())))));
        LinearLayout body = BibleUi.column(a);
        for (BibleData.Daily d : db.dailies()) {
            String[] v = pick(a, d);
            LinearLayout card = BibleUi.column(a);
            card.setBackground(BibleUi.shape(a, BibleUi.card(a), 16));
            card.setPadding(BibleUi.dp(a, 16), BibleUi.dp(a, 14), BibleUi.dp(a, 8), BibleUi.dp(a, 8));
            TextView t = Ui.text(a, d.title, 17, BibleUi.title(a), Gravity.START);
            t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            card.addView(t);
            if (v != null) {
                TextView verse = Ui.text(a, "“" + v[1] + "”", 16, BibleUi.text(a), Gravity.START);
                verse.setPadding(0, BibleUi.dp(a, 8), BibleUi.dp(a, 8), 0);
                card.addView(verse);
                TextView r = Ui.text(a, v[0], 14, BibleUi.red(), Gravity.START);
                r.setPadding(0, BibleUi.dp(a, 4), 0, 0);
                card.addView(r);
            }
            if (d.notify) {
                TextView nt = Ui.text(a, "Aviso diario a las " + BibleUi.clock(d.time), 12, BibleUi.title(a), Gravity.START);
                nt.setPadding(0, BibleUi.dp(a, 6), 0, 0);
                card.addView(nt);
            }
            LinearLayout acts = new LinearLayout(a);
            acts.setGravity(Gravity.END);
            final String text = v == null ? "" : v[0] + "\n" + v[1];
            int tint = BibleUi.title(a);
            acts.addView(BibleUi.iconBtn(a, R.drawable.ic_copy, tint, () -> copy(a, text)), BibleUi.dp(a, 44), BibleUi.dp(a, 44));
            acts.addView(BibleUi.iconBtn(a, R.drawable.ic_send, tint, () -> share(a, text)), BibleUi.dp(a, 44), BibleUi.dp(a, 44));
            acts.addView(BibleUi.iconBtn(a, R.drawable.ic_restore, tint, () -> { pick(a, d, true); n.refresh(); }), BibleUi.dp(a, 44), BibleUi.dp(a, 44));
            acts.addView(BibleUi.iconBtn(a, R.drawable.ic_edit, tint, () -> n.push(() -> editor(n, d))), BibleUi.dp(a, 44), BibleUi.dp(a, 44));
            acts.addView(BibleUi.iconBtn(a, R.drawable.ic_trash, tint, () -> BibleUi.confirm(a, "¿De verdad quieres eliminar «" + d.title + "»?", () -> {
                BibleAlarm.cancel(a, "daily", d.id);
                db.deleteDaily(d.id);
                n.refresh();
            })), BibleUi.dp(a, 44), BibleUi.dp(a, 44));
            card.addView(acts);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(BibleUi.dp(a, 14), BibleUi.dp(a, 8), BibleUi.dp(a, 14), BibleUi.dp(a, 4));
            body.addView(card, lp);
        }
        if (db.dailies().isEmpty()) body.addView(BibleUi.empty(a, "No hay colecciones. Toca + para crear una."));
        root.addView(BibleUi.scroll(a, body), new LinearLayout.LayoutParams(-1, 0, 1));
        return root;
    }

    static View editor(BibleUi.Nav n, BibleData.Daily d) {
        Activity a = n.act;
        LinearLayout root = BibleUi.column(a);
        root.addView(BibleUi.header(a, d.id > 0 ? "Editar colección" : "Nueva colección", n::back));
        LinearLayout body = BibleUi.column(a);
        body.setPadding(BibleUi.dp(a, 16), BibleUi.dp(a, 8), BibleUi.dp(a, 16), BibleUi.dp(a, 24));
        EditText title = new EditText(a);
        title.setHint("Título");
        title.setText(d.title);
        title.setSingleLine(true);
        title.setTextColor(BibleUi.text(a));
        title.setHintTextColor(BibleUi.title(a));
        body.addView(title, -1, -2);

        final Set<Integer> sel = new TreeSet<>(d.books);
        final List<CheckBox> boxes = new ArrayList<>();
        CheckBox all = new CheckBox(a);
        all.setText("Seleccionar todo");
        all.setTextColor(BibleUi.text(a));
        all.setChecked(sel.size() == 66);
        all.setPadding(0, BibleUi.dp(a, 6), 0, BibleUi.dp(a, 6));
        body.addView(all);
        boolean[] bulk = {false};
        all.setOnCheckedChangeListener((v, on) -> {
            bulk[0] = true;
            for (CheckBox b : boxes) b.setChecked(on);
            bulk[0] = false;
        });
        for (int i = 0; i < 66; i++) {
            if (i == 0) body.addView(BibleUi.section(a, "ANTIGUO TESTAMENTO"));
            if (i == 39) body.addView(BibleUi.section(a, "NUEVO TESTAMENTO"));
            CheckBox cb = new CheckBox(a);
            cb.setText(Bible.NAMES[i]);
            cb.setTextColor(BibleUi.text(a));
            cb.setChecked(sel.contains(i));
            final int bk = i;
            cb.setOnCheckedChangeListener((v, on) -> {
                if (on) sel.add(bk); else sel.remove(bk);
                if (!bulk[0]) { bulk[0] = true; all.setChecked(sel.size() == 66); bulk[0] = false; }
            });
            boxes.add(cb);
            body.addView(cb);
        }
        body.addView(BibleUi.section(a, "AVISO DIARIO"));
        CheckBox notify = new CheckBox(a);
        notify.setText("Mostrar el verso cada día");
        notify.setTextColor(BibleUi.text(a));
        notify.setChecked(d.notify);
        body.addView(notify);
        final int[] time = {d.time};
        TextView timeBtn = BibleUi.button(a, "Hora: " + BibleUi.clock(time[0]), BibleUi.card(a), BibleUi.text(a), () -> { });
        timeBtn.setOnClickListener(v -> new TimePickerDialog(a, (tp, h, m) -> {
            time[0] = h * 60 + m;
            timeBtn.setText("Hora: " + BibleUi.clock(time[0]));
        }, time[0] / 60, time[0] % 60, true).show());
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.topMargin = BibleUi.dp(a, 6);
        body.addView(timeBtn, tl);
        TextView save = BibleUi.button(a, "Guardar", Ui.BLUE, 0xFFFFFFFF, () -> {
            String name = title.getText().toString().trim();
            if (name.isEmpty()) { Util.toast(a, "Escribe un título"); return; }
            if (sel.isEmpty()) { Util.toast(a, "Elige al menos un libro"); return; }
            if (!sel.equals(new TreeSet<>(d.books))) { d.verse = ""; d.day = 0; }
            d.title = name;
            d.books = new ArrayList<>(sel);
            d.notify = notify.isChecked();
            d.time = time[0];
            d.id = BibleData.get(a).saveDaily(d);
            if (d.notify) { BibleUi.askNotifications(a); BibleAlarm.set(a, "daily", d.id, d.time); } else BibleAlarm.cancel(a, "daily", d.id);
            n.back();
            n.refresh();
        });
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = BibleUi.dp(a, 20);
        body.addView(save, sl);
        root.addView(BibleUi.scroll(a, body), new LinearLayout.LayoutParams(-1, 0, 1));
        return root;
    }
}
