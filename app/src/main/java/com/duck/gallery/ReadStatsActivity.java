package com.duck.gallery;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.text.SimpleDateFormat;
import java.util.*;

/** Reading time, finished books, daily goal, streaks and calendar. */
public class ReadStatsActivity extends Activity {
    private LinearLayout body;
    private TreeMap<String, Integer> days;
    private final Calendar month = Calendar.getInstance();

    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        page.setBackgroundColor(Look.background());
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(4), dp(4), dp(4), 0);
        head.addView(Ui.icon(this, R.drawable.ic_back, this::finish), dp(48), dp(48));
        TextView t = Ui.text(this, "Estadísticas de lectura", 22, Look.text(), Gravity.START | Gravity.CENTER_VERTICAL);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        head.addView(Ui.icon(this, R.drawable.ic_trash, () -> new Dlg(this).setTitle("¿Borrar el tiempo de lectura?")
                .setMessage("Se borran los minutos, las rachas y el calendario. Tus libros y su progreso no se tocan.")
                .setPositiveButton("Borrar", (d, w) -> { ReadLib.clearStats(); for (ReadLib.Rec r : ReadLib.all()) r.readSeconds = 0; ReadLib.save(); build(); })
                .setNegativeButton("Cancelar", null).show()), dp(48), dp(48));
        page.addView(head);
        ScrollView sv = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(8), dp(16), dp(24));
        sv.addView(body);
        page.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(page);
    }

    @Override protected void onResume() { super.onResume(); build(); }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Ui.round(this, Look.card(), 18));
        l.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(10);
        l.setLayoutParams(lp);
        return l;
    }

    private TextView big(String v, String label) {
        TextView t = Ui.text(this, v + "\n" + label, 13, 0xFF999999, Gravity.CENTER);
        t.setText(v + "\n" + label);
        return t;
    }

    private static String key(Calendar c) { return String.format(Locale.US, "%04d%02d%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH)); }

    private void build() {
        body.removeAllViews();
        days = ReadLib.days();
        int goal = ReadLib.goalMinutes(this);
        int today = days.containsKey(ReadLib.today()) ? days.get(ReadLib.today()) : 0;

        // goal
        LinearLayout g = card();
        g.addView(Ui.text(this, "Meta de hoy", 13, 0xFF999999, Gravity.START));
        TextView gt = Ui.text(this, (today / 60) + " de " + goal + " min", 22, Look.text(), Gravity.START);
        gt.setTypeface(Typeface.DEFAULT_BOLD);
        g.addView(gt);
        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(goal * 60);
        pb.setProgress(Math.min(goal * 60, today));
        g.addView(pb, -1, dp(10));
        TextView chg = Ui.text(this, today >= goal * 60 ? "¡Meta cumplida! 🎯  Cambiar meta" : "Cambiar meta diaria", 13, Ui.BLUE, Gravity.START);
        chg.setPadding(0, dp(8), 0, 0);
        chg.setOnClickListener(v -> new Dlg(this).setTitle("Meta diaria (minutos)").setItems(new String[]{"5 min", "10 min", "15 min", "20 min", "30 min", "45 min", "60 min", "90 min", "120 min"}, (d, i) -> {
            int[] m = {5, 10, 15, 20, 30, 45, 60, 90, 120};
            ReadLib.setGoal(this, m[i]);
            build();
        }).show());
        g.addView(chg);
        body.addView(g);

        // totals
        long total = 0;
        for (int s : days.values()) total += s;
        int finished = 0, reading = 0;
        for (ReadLib.Rec r : ReadLib.all()) { if (r.finished) finished++; else if (r.progress > 0.001f) reading++; }
        int[] st = streaks(goal);
        LinearLayout tot = card();
        LinearLayout r1 = new LinearLayout(this), r2 = new LinearLayout(this);
        for (TextView v : new TextView[]{big(ReaderActivity.fmtTime(total), "tiempo total"), big(String.valueOf(finished), "libros terminados"), big(String.valueOf(reading), "en lectura")}) { v.setTextColor(Look.text()); r1.addView(v, new LinearLayout.LayoutParams(0, -2, 1)); }
        for (TextView v : new TextView[]{big(st[0] + (st[0] == 1 ? " día" : " días"), "racha actual"), big(st[1] + (st[1] == 1 ? " día" : " días"), "mejor racha"), big(String.valueOf(days.size()), "días leídos")}) { v.setTextColor(Look.text()); r2.addView(v, new LinearLayout.LayoutParams(0, -2, 1)); }
        r2.setPadding(0, dp(12), 0, 0);
        tot.addView(r1); tot.addView(r2);
        tot.addView(Ui.text(this, "La racha cuenta los días seguidos en que leíste al menos 1 minuto.", 11, 0xFF999999, Gravity.START));
        body.addView(tot);

        // last 7 days
        LinearLayout wk = card();
        wk.addView(Ui.text(this, "Últimos 7 días", 13, 0xFF999999, Gravity.START));
        Calendar c = Calendar.getInstance();
        c.add(Calendar.DAY_OF_MONTH, -6);
        int max = Math.max(goal * 60, 60);
        for (int i = 0; i < 7; i++) {
            Integer s = days.get(key(c));
            int v = s == null ? 0 : s;
            max = Math.max(max, v);
            c.add(Calendar.DAY_OF_MONTH, 1);
        }
        LinearLayout bars = new LinearLayout(this);
        bars.setGravity(Gravity.BOTTOM);
        c = Calendar.getInstance();
        c.add(Calendar.DAY_OF_MONTH, -6);
        SimpleDateFormat dn = new SimpleDateFormat("EEE", new Locale("es"));
        for (int i = 0; i < 7; i++) {
            Integer s = days.get(key(c));
            int v = s == null ? 0 : s;
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            TextView mins = Ui.text(this, v == 0 ? "" : String.valueOf(Math.max(1, v / 60)), 10, 0xFF999999, Gravity.CENTER);
            col.addView(mins);
            View bar = new View(this);
            bar.setBackground(Ui.round(this, v >= goal * 60 ? 0xFF4CBB50 : Ui.BLUE, 5));
            col.addView(bar, dp(20), Math.max(dp(3), (int) (dp(90) * (v / (float) max))));
            col.addView(Ui.text(this, dn.format(c.getTime()), 10, 0xFF999999, Gravity.CENTER));
            bars.addView(col, new LinearLayout.LayoutParams(0, dp(130), 1));
            c.add(Calendar.DAY_OF_MONTH, 1);
        }
        wk.addView(bars);
        wk.addView(Ui.text(this, "Minutos por día · verde = meta cumplida", 11, 0xFF999999, Gravity.CENTER));
        body.addView(wk);

        // calendar
        body.addView(calendar(goal));

        // books
        LinearLayout bk = card();
        bk.addView(Ui.text(this, "Libros", 13, 0xFF999999, Gravity.START));
        List<ReadLib.Rec> list = new ArrayList<>(ReadLib.all());
        Collections.sort(list, (a, d) -> Long.compare(d.readSeconds, a.readSeconds));
        int shown = 0;
        for (ReadLib.Rec r : list) {
            if (r.progress <= 0.001f && r.readSeconds == 0) continue;
            if (shown++ >= 12) break;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, dp(8), 0, 0);
            TextView n = Ui.text(this, r.title, 14, Look.text(), Gravity.START);
            n.setSingleLine(); n.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(n);
            row.addView(Ui.text(this, (r.finished ? "Terminado" : Math.round(r.progress * 100) + " %") + " · " + ReaderActivity.fmtTime(r.readSeconds) + " leídos", 11, 0xFF999999, Gravity.START));
            ProgressBar p = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            p.setMax(100); p.setProgress(Math.round(r.progress * 100));
            row.addView(p, -1, dp(6));
            bk.addView(row);
        }
        if (shown == 0) bk.addView(Ui.text(this, "Aún no has empezado ningún libro.", 13, Look.text(), Gravity.START));
        body.addView(bk);
    }

    private int[] streaks(int goal) {
        int best = 0, run = 0;
        Calendar c = Calendar.getInstance();
        String first = days.isEmpty() ? null : days.firstKey();
        if (first == null) return new int[]{0, 0};
        Calendar d = Calendar.getInstance();
        d.set(Integer.parseInt(first.substring(0, 4)), Integer.parseInt(first.substring(4, 6)) - 1, Integer.parseInt(first.substring(6, 8)));
        String todayKey = key(c);
        while (key(d).compareTo(todayKey) <= 0) {
            Integer s = days.get(key(d));
            if (s != null && s >= 60) { run++; best = Math.max(best, run); } else run = 0;
            d.add(Calendar.DAY_OF_MONTH, 1);
        }
        // current streak: counts back from today, or from yesterday if today has not started yet
        Calendar k = Calendar.getInstance();
        Integer ts = days.get(key(k));
        if (ts == null || ts < 60) k.add(Calendar.DAY_OF_MONTH, -1);
        int cur = 0;
        while (true) {
            Integer s = days.get(key(k));
            if (s == null || s < 60) break;
            cur++;
            k.add(Calendar.DAY_OF_MONTH, -1);
        }
        return new int[]{cur, best};
    }

    private View calendar(int goal) {
        LinearLayout box = card();
        LinearLayout nav = new LinearLayout(this);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.addView(Ui.icon(this, R.drawable.ic_prev, () -> { month.add(Calendar.MONTH, -1); build(); }), dp(44), dp(44));
        String name = new SimpleDateFormat("MMMM yyyy", new Locale("es")).format(month.getTime());
        TextView t = Ui.text(this, name.substring(0, 1).toUpperCase(new Locale("es")) + name.substring(1), 16, Look.text(), Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        nav.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        nav.addView(Ui.icon(this, R.drawable.ic_next, () -> { month.add(Calendar.MONTH, 1); build(); }), dp(44), dp(44));
        box.addView(nav);
        GridLayout gl = new GridLayout(this);
        gl.setColumnCount(7);
        String[] hd = {"L", "M", "X", "J", "V", "S", "D"};
        int cell = (getResources().getDisplayMetrics().widthPixels - dp(32 + 28)) / 7;
        for (String s : hd) { TextView x = Ui.text(this, s, 11, 0xFF999999, Gravity.CENTER); gl.addView(x, new GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED))); x.setWidth(cell); }
        Calendar c = (Calendar) month.clone();
        c.set(Calendar.DAY_OF_MONTH, 1);
        int offset = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7;
        for (int i = 0; i < offset; i++) { View v = new View(this); gl.addView(v, cell, dp(36)); }
        int n = c.getActualMaximum(Calendar.DAY_OF_MONTH);
        String todayKey = key(Calendar.getInstance());
        for (int d = 1; d <= n; d++) {
            c.set(Calendar.DAY_OF_MONTH, d);
            String k = key(c);
            Integer s = days.get(k);
            TextView x = Ui.text(this, String.valueOf(d), 12, Look.text(), Gravity.CENTER);
            if (s != null && s > 0) {
                int level = s >= goal * 60 ? 0xFF4CBB50 : s >= 60 ? Ui.BLUE : 0x554A9BFF;
                x.setBackground(Ui.round(this, level, 18));
                x.setTextColor(s >= 60 ? Color.WHITE : Look.text());
            } else if (k.equals(todayKey)) x.setBackground(Ui.round(this, Look.active(), 18));
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = cell - dp(4); lp.height = dp(32); lp.setMargins(dp(2), dp(2), dp(2), dp(2));
            final String kk = k;
            final int secs = s == null ? 0 : s;
            x.setOnClickListener(v -> Util.toast(this, secs == 0 ? "No leíste ese día" : "Leíste " + ReaderActivity.fmtTime(secs)));
            gl.addView(x, lp);
        }
        box.addView(gl);
        box.addView(Ui.text(this, "Verde = meta cumplida · Azul = leíste · Toca un día para ver el tiempo", 11, 0xFF999999, Gravity.CENTER));
        return box;
    }
}
