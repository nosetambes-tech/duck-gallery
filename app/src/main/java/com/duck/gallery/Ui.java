package com.duck.gallery;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.*;

/** Small helpers to build screens in code with the app's look. */
final class Ui {
    static final int BLUE = 0xFF4A9BFF;

    static int dp(Context c, float v) { return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f); }

    static GradientDrawable round(Context c, int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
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

    static ImageView icon(Context c, int res, Runnable run) {
        ImageView i = new ImageView(c);
        i.setImageResource(res);
        i.setColorFilter(Look.text());
        i.setPadding(dp(c, 14), dp(c, 14), dp(c, 14), dp(c, 14));
        if (run != null) i.setOnClickListener(v -> run.run());
        return i;
    }

    static TextView pill(Context c, String s, Runnable run) {
        TextView t = text(c, s, 15, Color.WHITE, Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setBackground(round(c, BLUE, 28));
        t.setPadding(dp(c, 24), dp(c, 12), dp(c, 24), dp(c, 12));
        t.setOnClickListener(v -> run.run());
        return t;
    }

    /** Card with a colored icon, a title and a detail line. */
    static android.view.View card(Context c, int iconRes, int color, String title, String detail, Runnable run) {
        LinearLayout line = new LinearLayout(c);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 14));
        line.setBackground(round(c, Look.card(), 18));
        ImageView i = new ImageView(c);
        i.setImageResource(iconRes);
        i.setColorFilter(Color.WHITE);
        i.setPadding(dp(c, 8), dp(c, 8), dp(c, 8), dp(c, 8));
        i.setBackground(round(c, color, 20));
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
}
