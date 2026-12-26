package com.duck.gallery;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import java.util.ArrayList;
import java.util.List;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.*;

/** Small helpers to build screens in code with the app's look. */
final class Ui {
    static int BLUE = 0xFF4A9BFF; // the design color; Look.apply sets it from the person's choice

    static int dp(Context c, float v) { return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f); }

    static GradientDrawable round(Context c, int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        Look.style(g, dp(c, radiusDp));
        return g;
    }

    static TextView text(Context c, String s, int sp, int color, int gravity) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(gravity);
        return t;
    }

    /** Small "press" animation: the view shrinks a little while the finger is on it. Does not change clicks. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    static <T extends android.view.View> T press(T v) {
        v.setOnTouchListener((x, e) -> {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN: x.animate().scaleX(0.93f).scaleY(0.93f).setDuration(70).start(); break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL: x.animate().scaleX(1f).scaleY(1f).setDuration(140).start(); break;
                default: break;
            }
            return false;
        });
        return v;
    }

    static ImageView icon(Context c, int res, Runnable run) {
        ImageView i = press(new ImageView(c));
        i.setImageResource(res);
        i.setColorFilter(Look.text());
        i.setPadding(dp(c, 14), dp(c, 14), dp(c, 14), dp(c, 14));
        if (run != null) i.setOnClickListener(v -> run.run());
        return i;
    }

    static TextView pill(Context c, String s, Runnable run) {
        TextView t = press(text(c, s, 15, Look.onAccent(), Gravity.CENTER));
        t.setTypeface(Look.bold());
        t.setBackground(round(c, BLUE, 28));
        t.setPadding(dp(c, 24), dp(c, 12), dp(c, 24), dp(c, 12));
        t.setOnClickListener(v -> run.run());
        return t;
    }

    /** Card with a colored icon, a title and a detail line. */
    static android.view.View card(Context c, int iconRes, int color, String title, String detail, Runnable run) {
        LinearLayout line = press(new LinearLayout(c));
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 14));
        line.setBackground(round(c, Look.card(), 18));
        ImageView i = new ImageView(c);
        i.setImageResource(iconRes);
        i.setColorFilter(Color.WHITE);
        i.setPadding(dp(c, 8), dp(c, 8), dp(c, 8), dp(c, 8));
        i.setBackground(round(c, Look.retro ? 0xFF7C9A65 : color, 20));
        line.addView(i, dp(c, 40), dp(c, 40));
        LinearLayout words = new LinearLayout(c);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(c, 16), 0, 0, 0);
        words.addView(text(c, title, 17, Look.text(), Gravity.START));
        TextView d = text(c, detail, 13, 0xFF999999, Gravity.START);
        words.addView(d);
        line.addView(words);
        line.setOnClickListener(v -> run.run());
        FrameLayout outer = new FrameLayout(c);
        outer.setPadding(dp(c, 12), dp(c, 4), dp(c, 12), dp(c, 4));
        outer.addView(line, -1, -2);
        return outer;
    }

    /** Rounded pop-up list with an icon on each line, check marks and dividers; the same look as the gallery menu. */
    static final class Menu {
        private final Activity a;
        private final List<Object[]> rows = new ArrayList<>();
        private String title;
        private java.util.function.Supplier<android.app.Dialog> over;

        Menu(Activity a) { this.a = a; }

        /** Show above a dialog (a pop-up of the activity would hide behind it). */
        Menu in(java.util.function.Supplier<android.app.Dialog> dialog) { over = dialog; return this; }

        /** A title turns it into a centered card instead of a menu under the top-right corner. */
        Menu title(String t) { title = t; return this; }

        Menu add(String label, int icon, boolean on, Runnable run) {
            rows.add(new Object[]{label, icon, on, run});
            return this;
        }

        /** A line whose icon keeps its own color (for color swatches). */
        Menu add(String label, int icon, int tint, boolean on, Runnable run) {
            rows.add(new Object[]{label, icon, on, run, tint});
            return this;
        }

        Menu add(String label, int icon, Runnable run) { return add(label, icon, false, run); }

        Menu line() {
            if (!rows.isEmpty() && rows.get(rows.size() - 1) != null) rows.add(null);
            return this;
        }

        void show() {
            int w = dp(a, title != null ? 290 : 270);
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackground(round(a, Look.popup(), 26));
            box.setPadding(0, dp(a, 8), 0, dp(a, 8));
            if (title != null) {
                TextView t = text(a, title, 15, 0xFF999999, Gravity.START);
                t.setTypeface(Look.bold());
                t.setMaxLines(1);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                t.setPadding(dp(a, 22), dp(a, 10), dp(a, 22), dp(a, 8));
                box.addView(t, -1, -2);
            }
            PopupWindow[] popup = new PopupWindow[1];
            for (int i = 0; i < rows.size(); i++) {
                Object[] r = rows.get(i);
                if (r == null) {
                    if (i == rows.size() - 1) continue;
                    View line = new View(a);
                    line.setBackgroundColor(Look.light ? 0x1F000000 : 0x26FFFFFF);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(a, 1));
                    lp.setMargins(dp(a, 20), dp(a, 6), dp(a, 20), dp(a, 6));
                    box.addView(line, lp);
                    continue;
                }
                boolean on = (Boolean) r[2];
                int color = on ? BLUE : Look.text();
                LinearLayout row = new LinearLayout(a);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(a, 14), 0, dp(a, 14), 0);
                if (on) row.setBackground(round(a, Look.active(), 16));
                int res = (Integer) r[1];
                if (res != 0) {
                    ImageView ic = new ImageView(a);
                    ic.setImageResource(res);
                    ic.setColorFilter(r.length > 4 ? (Integer) r[4] : color);
                    row.addView(ic, dp(a, 22), dp(a, 22));
                }
                TextView label = text(a, (String) r[0], 16, color, Gravity.START);
                label.setPadding(res != 0 ? dp(a, 16) : dp(a, 8), 0, 0, 0);
                row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
                if (on) row.addView(text(a, "✓", 17, BLUE, Gravity.CENTER));
                Runnable run = (Runnable) r[3];
                row.setOnClickListener(v -> { popup[0].dismiss(); run.run(); });
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, dp(a, 48));
                rp.setMargins(dp(a, 8), dp(a, 1), dp(a, 8), dp(a, 1));
                box.addView(row, rp);
            }
            ScrollView sv = new ScrollView(a);
            sv.setVerticalScrollBarEnabled(false);
            sv.addView(box, -1, -2);
            box.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED);
            int max = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.72f);
            PopupWindow p = new PopupWindow(sv, w, Math.min(box.getMeasuredHeight(), max), true);
            popup[0] = p;
            p.setElevation(dp(a, 16));
            p.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            boolean center = title != null;
            sv.setPivotX(center ? w / 2f : w);
            sv.setPivotY(center ? box.getMeasuredHeight() / 2f : 0);
            sv.setScaleX(0.85f);
            sv.setScaleY(0.85f);
            sv.setAlpha(0f);
            android.app.Dialog top = over == null ? null : over.get();
            View decor = top != null && top.getWindow() != null ? top.getWindow().getDecorView() : a.getWindow().getDecorView();
            if (center) p.showAtLocation(decor, Gravity.CENTER, 0, 0);
            else p.showAtLocation(decor, Gravity.TOP | Gravity.END, dp(a, 10), dp(a, 84));
            sv.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(140).start();
        }
    }
}
