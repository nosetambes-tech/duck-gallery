package com.duck.gallery;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Reading plans: Cronológico, Canónico and Histórico, each in 365, 180 or 90 days. */
final class BiblePlans {
    private BiblePlans() { }

    static final String[] NAMES = {"Cronológico", "Canónico", "Histórico"};
    static final String[] MODES = {"365 días", "180 días", "90 días"};
    static final int[] COLORS = {0xFF66BB6A, 0xFFFBC02D, 0xFFEF5350};

    private static final Map<Integer, int[][][]> CACHE = new HashMap<>();

    /** days[day - 1] = list of {book, chapter}. */
    static synchronized int[][][] days(Context c, int plan, int mode) {
        int key = plan * 10 + mode;
        int[][][] have = CACHE.get(key);
        if (have != null) return have;
        int n = mode == 1 ? 365 : mode == 2 ? 180 : 90;
        List<List<int[]>> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add(new ArrayList<>());
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("bible/plans.txt"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t");
                if (p.length < 5 || Integer.parseInt(p[0]) != plan || Integer.parseInt(p[1]) != mode) continue;
                int day = Integer.parseInt(p[2]);
                if (day >= 1 && day <= n) out.get(day - 1).add(new int[]{Integer.parseInt(p[3]), Integer.parseInt(p[4])});
            }
        } catch (Exception ignored) { }
        int[][][] res = new int[n][][];
        for (int i = 0; i < n; i++) res[i] = out.get(i).toArray(new int[0][]);
        CACHE.put(key, res);
        return res;
    }

    private static String chapters(int[][] day) {
        StringBuilder sb = new StringBuilder();
        for (int[] ch : day) sb.append(sb.length() > 0 ? ", " : "").append(Bible.NAMES[ch[0]]).append(' ').append(ch[1]);
        return sb.toString();
    }

    private static boolean dayDone(int[][] day, int d, Set<String> viewed) {
        for (int[] ch : day) if (!viewed.contains(d + ":" + ch[0] + ":" + ch[1])) return false;
        return day.length > 0;
    }

    // ------------------------------------------------------------------ screens

    interface Open { void open(int book, int chapter); }

    static View list(BibleUi.Nav n, Open open) {
        Activity a = n.act;
        BibleData db = BibleData.get(a);
        LinearLayout root = BibleUi.column(a);
        root.addView(BibleUi.header(a, "Planes de lectura", n::back));
        LinearLayout body = BibleUi.column(a);
        for (int p = 1; p <= 3; p++) {
            final int plan = p;
            int[] st = db.planState(p);
            String sub = "Toca para empezar";
            if (st != null) {
                int[][][] days = days(a, p, st[0]);
                Set<String> viewed = db.planViewed(p, st[0]);
                int done = 0;
                for (int d = 0; d < days.length; d++) if (dayDone(days[d], d + 1, viewed)) done++;
                long cur = BibleUi.today() - st[1] + 1;
                sub = MODES[st[0] - 1] + " · " + done + " de " + days.length + " días leídos" + (cur >= 1 && cur <= days.length ? " · hoy: día " + cur : "");
            }
            LinearLayout r = BibleUi.row(a, NAMES[p - 1], sub, BibleUi.iconBtn(a, R.drawable.ic_next, BibleUi.title(a), null), () -> {
                if (db.planState(plan) != null) n.push(() -> view(n, plan, open));
                else start(n, plan, open);
            });
            body.addView(r);
            body.addView(BibleUi.line(a));
        }
        root.addView(BibleUi.scroll(a, body), new LinearLayout.LayoutParams(-1, 0, 1));
        return root;
    }

    /** Choose how long, then the starting day. */
    static void start(BibleUi.Nav n, int plan, Open open) {
        Activity a = n.act;
        String[] items = new String[3];
        for (int i = 0; i < 3; i++) items[i] = MODES[i];
        new Dlg(a).setTitle(NAMES[plan - 1]).setItems(items, (d, which) -> {
            Calendar k = Calendar.getInstance();
            DatePickerDialog dp = new DatePickerDialog(a, (v, y, m, day) -> {
                Calendar s = Calendar.getInstance();
                s.set(y, m, day, 12, 0, 0);
                long ts = s.getTimeInMillis();
                long sd = (ts + s.getTimeZone().getOffset(ts)) / 86400000L;
                BibleData.get(a).startPlan(plan, which + 1, sd);
                n.push(() -> view(n, plan, open));
            }, k.get(Calendar.YEAR), k.get(Calendar.MONTH), k.get(Calendar.DAY_OF_MONTH));
            dp.setTitle("Seleccionar día de inicio");
            dp.show();
        }).setNegativeButton("CANCELAR", null).show();
    }

    static View view(BibleUi.Nav n, int plan, Open open) {
        Activity a = n.act;
        BibleData db = BibleData.get(a);
        int[] st = db.planState(plan);
        LinearLayout root = BibleUi.column(a);
        if (st == null) { root.addView(BibleUi.header(a, NAMES[plan - 1], n::back)); return root; }
        final int mode = st[0];
        final long startDay = st[1];
        int[][][] days = days(a, plan, mode);
        Set<String> viewed = db.planViewed(plan, mode);
        int tint = BibleUi.title(a);
        root.addView(BibleUi.header(a, NAMES[plan - 1] + " · " + MODES[mode - 1], n::back,
                BibleUi.iconBtn(a, R.drawable.ic_timer, tint, () -> notifyDialog(a, plan, n)),
                BibleUi.iconBtn(a, R.drawable.ic_stop, tint, () -> new Dlg(a).setMessage("¿Realmente quieres detener este plan?")
                        .setPositiveButton("DETENER", (d, w) -> {
                            BibleAlarm.cancel(a, "plan", plan);
                            db.stopPlan(plan);
                            n.back();
                            n.refresh();
                        }).setNegativeButton("CANCELAR", null).show())));
        int done = 0;
        for (int d = 0; d < days.length; d++) if (dayDone(days[d], d + 1, viewed)) done++;
        TextView prog = Ui.text(a, done + " de " + days.length + " días leídos · " + (done * 100 / days.length) + "%", 14, BibleUi.title(a), Gravity.START);
        prog.setPadding(BibleUi.dp(a, 18), BibleUi.dp(a, 10), BibleUi.dp(a, 18), BibleUi.dp(a, 4));
        root.addView(prog);
        ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(days.length);
        bar.setProgress(done);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, BibleUi.dp(a, 6));
        bl.setMargins(BibleUi.dp(a, 18), 0, BibleUi.dp(a, 18), BibleUi.dp(a, 6));
        root.addView(bar, bl);

        LinearLayout body = BibleUi.column(a);
        long today = BibleUi.today();
        int curMonth = -1;
        LinearLayout monthBox = null;
        int openMonth = Integer.MIN_VALUE;
        long cur = today - startDay + 1;
        for (int d = 1; d <= days.length; d++) {
            Calendar k = BibleUi.dayToCal(startDay + d - 1);
            int ym = k.get(Calendar.YEAR) * 12 + k.get(Calendar.MONTH);
            if (ym != curMonth) {
                curMonth = ym;
                final LinearLayout box = BibleUi.column(a);
                monthBox = box;
                boolean expand = cur >= 1 && cur <= days.length ? (startDay + cur - 1 == startDay + d - 1 || sameMonth(startDay + cur - 1, ym)) : d == 1;
                box.setVisibility(expand ? View.VISIBLE : View.GONE);
                TextView mh = Ui.text(a, BibleUi.MONTHS[k.get(Calendar.MONTH)] + " " + k.get(Calendar.YEAR), 16, BibleUi.title(a), Gravity.START);
                mh.setTypeface(Typeface.DEFAULT_BOLD);
                mh.setBackgroundColor(BibleUi.card(a));
                mh.setPadding(BibleUi.dp(a, 18), BibleUi.dp(a, 12), BibleUi.dp(a, 18), BibleUi.dp(a, 12));
                mh.setOnClickListener(v -> box.setVisibility(box.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
                body.addView(mh);
                body.addView(box);
            }
            final int day = d;
            boolean ok = dayDone(days[d - 1], d, viewed);
            ImageView mark = new ImageView(a);
            mark.setImageResource(R.drawable.ic_check);
            mark.setColorFilter(ok ? COLORS[mode - 1] : 0x00000000);
            String t = "Día " + d + " · " + k.get(Calendar.DAY_OF_MONTH) + " " + BibleUi.MONTHS[k.get(Calendar.MONTH)].substring(0, 3).toLowerCase() + (d == cur ? " · HOY" : "");
            LinearLayout r = BibleUi.row(a, t, chapters(days[d - 1]), mark, () -> n.push(() -> dayView(n, plan, mode, day, open)));
            if (d == cur) r.setBackgroundColor(BibleUi.pressed(a));
            monthBox.addView(r);
            monthBox.addView(BibleUi.line(a));
        }
        root.addView(BibleUi.scroll(a, body), new LinearLayout.LayoutParams(-1, 0, 1));
        return root;
    }

    private static boolean sameMonth(long day, int ym) {
        Calendar k = BibleUi.dayToCal(day);
        return k.get(Calendar.YEAR) * 12 + k.get(Calendar.MONTH) == ym;
    }

    static View dayView(BibleUi.Nav n, int plan, int mode, int day, Open open) {
        Activity a = n.act;
        BibleData db = BibleData.get(a);
        int[][][] days = days(a, plan, mode);
        int[] st = db.planState(plan);
        LinearLayout root = BibleUi.column(a);
        if (st == null) return root;
        Calendar k = BibleUi.dayToCal(st[1] + day - 1);
        root.addView(BibleUi.header(a, "Día " + day + " · " + k.get(Calendar.DAY_OF_MONTH) + " " + BibleUi.MONTHS[k.get(Calendar.MONTH)], n::back));
        Set<String> viewed = db.planViewed(plan, mode);
        LinearLayout body = BibleUi.column(a);
        for (int[] ch : days[day - 1]) {
            boolean on = viewed.contains(day + ":" + ch[0] + ":" + ch[1]);
            CheckBox cb = new CheckBox(a);
            cb.setChecked(on);
            cb.setOnClickListener(v -> {
                db.planView(plan, mode, day, ch[0], ch[1], cb.isChecked());
                n.refresh();
                finished(n, plan, mode);
            });
            body.addView(BibleUi.row(a, Bible.NAMES[ch[0]] + " " + ch[1], on ? "Leído" : "Toca para leer", cb, () -> {
                db.planView(plan, mode, day, ch[0], ch[1], true);
                n.close();
                open.open(ch[0], ch[1]);
            }));
            body.addView(BibleUi.line(a));
        }
        LinearLayout nav = new LinearLayout(a);
        nav.setPadding(BibleUi.dp(a, 12), BibleUi.dp(a, 16), BibleUi.dp(a, 12), BibleUi.dp(a, 16));
        TextView all = BibleUi.button(a, "Marcar el día como leído", Ui.BLUE, 0xFFFFFFFF, () -> {
            for (int[] ch : days[day - 1]) db.planView(plan, mode, day, ch[0], ch[1], true);
            n.refresh();
            finished(n, plan, mode);
        });
        nav.addView(all, new LinearLayout.LayoutParams(0, -2, 1));
        body.addView(nav);
        LinearLayout pn = new LinearLayout(a);
        pn.setGravity(Gravity.CENTER);
        if (day > 1) pn.addView(BibleUi.button(a, "‹ Día " + (day - 1), BibleUi.card(a), BibleUi.text(a), () -> { n.back(); n.push(() -> dayView(n, plan, mode, day - 1, open)); }));
        if (day < days.length) {
            TextView nx = BibleUi.button(a, "Día " + (day + 1) + " ›", BibleUi.card(a), BibleUi.text(a), () -> { n.back(); n.push(() -> dayView(n, plan, mode, day + 1, open)); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.leftMargin = BibleUi.dp(a, 12);
            pn.addView(nx, lp);
        }
        body.addView(pn);
        root.addView(BibleUi.scroll(a, body), new LinearLayout.LayoutParams(-1, 0, 1));
        return root;
    }

    private static void finished(BibleUi.Nav n, int plan, int mode) {
        BibleData db = BibleData.get(n.act);
        int[][][] days = days(n.act, plan, mode);
        Set<String> viewed = db.planViewed(plan, mode);
        for (int d = 0; d < days.length; d++) if (!dayDone(days[d], d + 1, viewed)) return;
        new Dlg(n.act).setMessage("¡Enhorabuena! ¡Has leído todo este plan!").setPositiveButton("ACEPTAR", null).show();
    }

    static void notifyDialog(Activity a, int plan, BibleUi.Nav n) {
        BibleData db = BibleData.get(a);
        int[] st = db.planState(plan);
        if (st == null) return;
        String[] items = {st[2] != 0 ? "Quitar el aviso diario" : "Avisar cada día", "Cambiar la hora (" + BibleUi.clock(st[3]) + ")"};
        new Dlg(a).setTitle("Aviso de lectura").setItems(items, (d, which) -> {
            if (which == 0) {
                boolean on = st[2] == 0;
                db.planNotify(plan, on, st[3]);
                if (on) { BibleUi.askNotifications(a); BibleAlarm.set(a, "plan", plan, st[3]); } else BibleAlarm.cancel(a, "plan", plan);
                Util.toast(a, on ? "Aviso diario a las " + BibleUi.clock(st[3]) : "Aviso quitado");
            } else {
                new TimePickerDialog(a, (tp, h, m) -> {
                    db.planNotify(plan, st[2] != 0, h * 60 + m);
                    if (st[2] != 0) BibleAlarm.set(a, "plan", plan, h * 60 + m);
                    Util.toast(a, "Hora: " + BibleUi.clock(h * 60 + m));
                }, st[3] / 60, st[3] % 60, true).show();
            }
        }).setNegativeButton("CERRAR", null).show();
    }
}
