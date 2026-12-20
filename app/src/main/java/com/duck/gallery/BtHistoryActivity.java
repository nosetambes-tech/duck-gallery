package com.duck.gallery;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.io.File;
import java.util.*;

/** Bluetooth transfers already made. Removing an entry never deletes the file. */
public class BtHistoryActivity extends Activity {
    private LinearLayout list;
    private int filter; // 0 all, 1 sent, 2 received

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
        head.setPadding(dp(4), dp(8), dp(4), 0);
        head.addView(Ui.icon(this, R.drawable.ic_back, this::finish), dp(48), dp(48));
        TextView t = Ui.text(this, "Historial", 24, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        head.addView(Ui.icon(this, R.drawable.ic_trash, () -> {
            if (BtHistory.all().isEmpty()) { Util.toast(this, "No hay nada que borrar"); return; }
            Util.confirm(this, "¿Borrar todo el historial? Los archivos no se borran.", () -> { BtHistory.clear(); build(); });
        }), dp(48), dp(48));
        page.addView(head);
        LinearLayout chips = new LinearLayout(this);
        chips.setPadding(dp(12), dp(6), dp(12), dp(6));
        String[] n = {"Todo", "Enviados", "Recibidos"};
        for (int i = 0; i < n.length; i++) {
            final int k = i;
            boolean on = filter == i;
            TextView c = Ui.text(this, n[i], 14, on ? Color.WHITE : Look.text(), Gravity.CENTER);
            c.setBackground(Ui.round(this, on ? Ui.BLUE : Look.card(), 18));
            c.setPadding(dp(16), dp(8), dp(16), dp(8));
            c.setOnClickListener(v -> { filter = k; recreateChips(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(8);
            chips.addView(c, lp);
        }
        chipsRow = chips;
        page.addView(chips);
        ScrollView sv = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), dp(4), dp(12), dp(24));
        sv.addView(list, -1, -2);
        page.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(page);
    }

    private LinearLayout chipsRow;

    private void recreateChips() {
        String[] n = {"Todo", "Enviados", "Recibidos"};
        for (int i = 0; i < chipsRow.getChildCount(); i++) {
            TextView c = (TextView) chipsRow.getChildAt(i);
            boolean on = filter == i;
            c.setTextColor(on ? Color.WHITE : Look.text());
            c.setBackground(Ui.round(this, on ? Ui.BLUE : Look.card(), 18));
        }
        build();
    }

    @Override protected void onResume() { super.onResume(); build(); }

    private void build() {
        list.removeAllViews();
        int shown = 0;
        for (BtHistory.Rec r : BtHistory.all()) {
            if (filter == 1 && !r.sent || filter == 2 && r.sent) continue;
            list.addView(row(r));
            shown++;
        }
        if (shown == 0) {
            TextView e = Ui.text(this, "Aquí aparecerán los archivos que envíes o recibas por Bluetooth", 15, 0xFF999999, Gravity.CENTER);
            e.setPadding(dp(32), dp(80), dp(32), 0);
            list.addView(e);
        }
    }

    private View row(BtHistory.Rec r) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(14), dp(12), dp(10), dp(12));
        line.setBackground(Ui.round(this, Look.card(), 20));
        ImageView ic = new ImageView(this);
        ic.setImageResource(r.sent ? R.drawable.ic_send : R.drawable.ic_download);
        ic.setColorFilter(Color.WHITE);
        ic.setPadding(dp(9), dp(9), dp(9), dp(9));
        ic.setBackground(Ui.round(this, r.sent ? Ui.BLUE : 0xFF1F9E8F, 20));
        line.addView(ic, dp(40), dp(40));
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setPadding(dp(12), 0, dp(6), 0);
        TextView nm = Ui.text(this, r.name.contains("/") ? r.name.substring(r.name.lastIndexOf('/') + 1) : r.name, 16, Look.text(), Gravity.START);
        nm.setMaxLines(1);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        w.addView(nm);
        TextView sub = Ui.text(this, (r.sent ? "A " : "De ") + r.device + " · " + BtHub.size(r.size) + " · "
                + DateFormat.format("d MMM, HH:mm", r.time), 12, 0xFF999999, Gravity.START);
        sub.setMaxLines(2);
        w.addView(sub);
        String st; int col;
        switch (r.status) {
            case BtProto.DONE: st = "Completado"; col = 0xFF43A047; break;
            case BtProto.CANCELLED: st = "Cancelado"; col = 0xFF999999; break;
            case BtProto.SKIPPED: st = "Ya existía"; col = 0xFF999999; break;
            default: st = "Fallido"; col = 0xFFE0434B;
        }
        TextView s = Ui.text(this, st, 12, col, Gravity.START);
        s.setTypeface(Typeface.DEFAULT_BOLD);
        w.addView(s);
        line.addView(w, new LinearLayout.LayoutParams(0, -2, 1));
        line.addView(Ui.icon(this, R.drawable.ic_more, () -> menu(r)), dp(40), dp(40));
        line.setOnClickListener(v -> menu(r));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(8);
        line.setLayoutParams(lp);
        return line;
    }

    private void menu(BtHistory.Rec r) {
        File f = r.path.isEmpty() ? null : new File(r.path);
        boolean has = f != null && f.isFile();
        Ui.Menu m = new Ui.Menu(this).title(r.name);
        if (has) {
            m.add("Abrir", R.drawable.ic_folder, () -> BtHub.open(this, f));
            m.add("Compartir", R.drawable.ic_send, () -> {
                Intent send = new Intent(Intent.ACTION_SEND).setType(ArchiveProvider.mime(f)).putExtra(Intent.EXTRA_STREAM, ArchiveProvider.uri(f))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try { startActivity(Intent.createChooser(send, "Enviar")); } catch (RuntimeException e) { Util.toast(this, "No se pudo compartir"); }
            });
        } else m.add("El archivo ya no está en el teléfono", R.drawable.ic_info, () -> { });
        m.line();
        m.add("Quitar del historial", R.drawable.ic_trash, () -> { BtHistory.remove(r.id); build(); });
        m.show();
    }
}
