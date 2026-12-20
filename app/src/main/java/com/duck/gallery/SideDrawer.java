package com.duck.gallery;

import android.animation.TimeInterpolator;
import android.app.Activity;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Left side drawer with the same look as the Documentos one; entries are given by the section. */
final class SideDrawer {
    interface Fill { void fill(SideDrawer d); }

    private final Activity a;
    private FrameLayout overlay;
    private LinearLayout col;

    SideDrawer(Activity a) { this.a = a; }

    private int dp(float v) { return Ui.dp(a, v); }

    boolean isOpen() { return overlay != null; }

    void open(String title, Fill fill) {
        if (overlay != null) return;
        final FrameLayout ov = new FrameLayout(a);
        ov.setBackgroundColor(0x88000000);
        ov.setOnClickListener(v -> close());
        ov.setClickable(true);
        ScrollView sv = new ScrollView(a);
        sv.setBackgroundColor(Look.dialog());
        col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, dp(24), 0, dp(24));
        TextView head = Ui.text(a, title, 24, Ui.BLUE, Gravity.START);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setPadding(dp(24), dp(12), dp(24), dp(16));
        col.addView(head);
        fill.fill(this);
        sv.addView(col, -1, -2);
        ov.addView(sv, new FrameLayout.LayoutParams(dp(290), -1, Gravity.START));
        overlay = ov;
        a.addContentView(ov, new ViewGroup.LayoutParams(-1, -1));
        TimeInterpolator in = new DecelerateInterpolator(1.6f);
        sv.setTranslationX(-dp(290));
        sv.animate().translationX(0).setDuration(220).setInterpolator(in).start();
        ov.setAlpha(0f);
        ov.animate().alpha(1f).setDuration(180).start();
    }

    void close() {
        final View ov = overlay;
        if (ov == null) return;
        overlay = null;
        ov.animate().alpha(0f).setDuration(140).withEndAction(() -> {
            if (ov.getParent() instanceof ViewGroup) ((ViewGroup) ov.getParent()).removeView(ov);
        }).start();
    }

    SideDrawer section(String s) {
        TextView t = Ui.text(a, s, 13, 0xFF999999, Gravity.START);
        t.setPadding(dp(24), dp(16), dp(24), dp(4));
        col.addView(t);
        return this;
    }

    SideDrawer entry(int icon, String name, boolean on, Runnable run) {
        LinearLayout l = new LinearLayout(a);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(dp(24), 0, dp(16), 0);
        if (on) l.setBackground(Ui.round(a, Look.active(), 28));
        ImageView i = new ImageView(a);
        i.setImageResource(icon);
        i.setColorFilter(Look.text());
        l.addView(i, dp(22), dp(22));
        TextView t = Ui.text(a, name, 16, Look.text(), Gravity.START);
        t.setPadding(dp(20), 0, 0, 0);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        l.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        l.setOnClickListener(v -> { close(); run.run(); });
        FrameLayout f = new FrameLayout(a);
        f.setPadding(dp(8), dp(2), dp(8), dp(2));
        f.addView(l, -1, dp(52));
        col.addView(f);
        return this;
    }
}
