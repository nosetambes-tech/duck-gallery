package com.duck.gallery;

import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

/** The app's own rounded dialog card (icon badge, title, text, pill buttons). Works like AlertDialog.Builder for the simple cases. */
final class Dlg {
    private final Activity a;
    private CharSequence title, message;
    private CharSequence[] items;
    private int checked = -1;
    private DialogInterface.OnClickListener itemListener;
    private CharSequence posText, negText, neuText;
    private DialogInterface.OnClickListener pos, neg, neu;
    private View view;
    private int icon;
    private boolean cancelable = true;

    Dlg(Activity a) { this.a = a; }

    Dlg setTitle(CharSequence t) { title = t; return this; }
    Dlg setMessage(CharSequence m) { message = m; return this; }
    Dlg setView(View v) { view = v; return this; }
    Dlg setIcon(int res) { icon = res; return this; }
    Dlg setCancelable(boolean c) { cancelable = c; return this; }
    Dlg setItems(CharSequence[] i, DialogInterface.OnClickListener l) { items = i; itemListener = l; return this; }
    Dlg setSingleChoiceItems(CharSequence[] i, int selected, DialogInterface.OnClickListener l) { items = i; checked = selected; itemListener = l; return this; }
    Dlg setPositiveButton(CharSequence t, DialogInterface.OnClickListener l) { posText = t; pos = l; return this; }
    Dlg setNegativeButton(CharSequence t, DialogInterface.OnClickListener l) { negText = t; neg = l; return this; }
    Dlg setNeutralButton(CharSequence t, DialogInterface.OnClickListener l) { neuText = t; neu = l; return this; }

    private int dp(float v) { return Ui.dp(a, v); }

    private int pickIcon(int[] tint) {
        String s = ((title == null ? "" : title) + " " + (message == null ? "" : message)).toLowerCase(Locale.ROOT);
        tint[0] = Ui.BLUE;
        if (s.contains("papelera") || s.contains("eliminar") || s.contains("borrar") || s.contains("para siempre")) { tint[0] = 0xFFE0434B; return R.drawable.ic_trash; }
        if (s.contains("salir") || s.contains("perder") || s.contains("descart") || s.contains("sin guardar")) { tint[0] = 0xFFF07427; return R.drawable.ic_undo; }
        if (s.contains("bóveda") || s.contains("contraseña") || s.contains("candado")) return R.drawable.ic_lock;
        if (s.contains("guardar")) return R.drawable.ic_save;
        if (s.contains("mover")) return R.drawable.ic_move;
        if (s.contains("renombrar") || s.contains("nombre")) return R.drawable.ic_edit;
        if (s.contains("buscar")) return R.drawable.ic_search;
        if (s.contains("ordenar")) return R.drawable.ic_sort;
        return R.drawable.ic_info;
    }

    Dialog show() {
        final Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.round(a, Look.dialog(), 30));
        box.setPadding(dp(22), dp(22), dp(22), dp(14));

        int[] tint = new int[1];
        int res = icon != 0 ? icon : pickIcon(tint);
        if (icon != 0) tint[0] = Ui.BLUE;
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView badge = new ImageView(a);
        badge.setImageResource(res);
        badge.setColorFilter(Color.WHITE);
        badge.setPadding(dp(10), dp(10), dp(10), dp(10));
        badge.setBackground(Ui.round(a, tint[0], 22));
        head.addView(badge, dp(44), dp(44));
        TextView t = Ui.text(a, title != null ? title.toString() : message != null && items == null ? message.toString() : "", title != null ? 20 : 17, Look.text(), Gravity.START);
        t.setTypeface(title != null ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        t.setPadding(dp(14), 0, 0, 0);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        box.addView(head);
        if (title != null && message != null) {
            TextView m = Ui.text(a, message.toString(), 15, Look.light ? 0xFF555555 : 0xFFC4C4C8, Gravity.START);
            m.setPadding(0, dp(14), 0, 0);
            m.setLineSpacing(0, 1.1f);
            box.addView(m);
        }
        if (view != null) {
            if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
            LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(-1, -2);
            vl.topMargin = dp(12);
            box.addView(view, vl);
        }
        if (items != null) {
            LinearLayout list = new LinearLayout(a);
            list.setOrientation(LinearLayout.VERTICAL);
            for (int i = 0; i < items.length; i++) {
                final int which = i;
                boolean on = i == checked;
                LinearLayout row = new LinearLayout(a);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(16), 0, dp(14), 0);
                if (on) row.setBackground(Ui.round(a, Look.active(), 16));
                TextView label = Ui.text(a, items[i].toString(), 16, on ? Ui.BLUE : Look.text(), Gravity.START);
                row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
                if (on) row.addView(Ui.text(a, "✓", 17, Ui.BLUE, Gravity.CENTER));
                row.setOnClickListener(v -> { d.dismiss(); if (itemListener != null) itemListener.onClick(d, which); });
                list.addView(row, new LinearLayout.LayoutParams(-1, dp(48)));
            }
            ScrollView sv = new ScrollView(a);
            sv.setVerticalScrollBarEnabled(false);
            sv.addView(list);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, Math.min(dp(48) * items.length, (int) (a.getResources().getDisplayMetrics().heightPixels * 0.5f)));
            sl.topMargin = dp(12);
            box.addView(sv, sl);
        }
        if (posText != null || negText != null || neuText != null) {
            LinearLayout buttons = new LinearLayout(a);
            buttons.setGravity(Gravity.CENTER_VERTICAL);
            buttons.setPadding(0, dp(18), 0, 0);
            if (neuText != null) {
                TextView n = Ui.text(a, neuText.toString(), 15, Look.text(), Gravity.CENTER);
                n.setPadding(dp(8), 0, dp(8), 0);
                n.setOnClickListener(v -> { d.dismiss(); if (neu != null) neu.onClick(d, DialogInterface.BUTTON_NEUTRAL); });
                buttons.addView(n, -2, dp(46));
            }
            View gap = new View(a);
            buttons.addView(gap, new LinearLayout.LayoutParams(0, 1, 1));
            if (negText != null) {
                TextView n = Ui.text(a, negText.toString(), 15, Look.text(), Gravity.CENTER);
                n.setBackground(Ui.round(a, Look.card(), 23));
                n.setPadding(dp(20), 0, dp(20), 0);
                n.setOnClickListener(v -> { d.dismiss(); if (neg != null) neg.onClick(d, DialogInterface.BUTTON_NEGATIVE); });
                LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-2, dp(46));
                nl.rightMargin = dp(8);
                buttons.addView(n, nl);
            }
            if (posText != null) {
                TextView p = Ui.text(a, posText.toString(), 15, Color.WHITE, Gravity.CENTER);
                p.setTypeface(Typeface.DEFAULT_BOLD);
                p.setBackground(Ui.round(a, tint[0] == Ui.BLUE || icon != 0 ? Ui.BLUE : tint[0], 23));
                p.setPadding(dp(22), 0, dp(22), 0);
                p.setOnClickListener(v -> { d.dismiss(); if (pos != null) pos.onClick(d, DialogInterface.BUTTON_POSITIVE); });
                buttons.addView(p, -2, dp(46));
            }
            box.addView(buttons);
        }
        ScrollView outer = new ScrollView(a);
        outer.setVerticalScrollBarEnabled(false);
        outer.addView(box);
        d.setContentView(outer);
        d.setCancelable(cancelable);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        d.show();
        w.setLayout(a.getResources().getDisplayMetrics().widthPixels - dp(40), -2);
        return d;
    }
}
