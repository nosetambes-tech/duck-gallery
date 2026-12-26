package com.duck.gallery;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.*;

import java.util.ArrayDeque;
import java.util.Calendar;
import java.util.Deque;
import java.util.function.Supplier;

/** Colors and small building blocks shared by the Bible screens. */
final class BibleUi {
    private BibleUi() { }

    static final String[] MONTHS = {"Enero", "Febrero", "Marzo", "Abril", "Mayo", "Junio", "Julio", "Agosto", "Septiembre", "Octubre", "Noviembre", "Diciembre"};
    static final String[] FONTS = {"Sans", "Serif", "Monoespaciada", "Condensada", "Cursiva"};
    private static final int[] HL_DAY = {0xFFBBDEFB, 0xFFFFF9C4, 0xFFF8BBD0, 0xFFC8E6C9, 0xFFFDD7B2, 0xFFFE9898, 0xFFE5BAF9, 0xFF87DDCE};
    private static final int[] HL_NIGHT = {0xFF4A5F73, 0xFF76724F, 0xFF714A57, 0xFF526552, 0xFFFDD7B2, 0xFFFE9898, 0xFFE5BAF9, 0xFF87DDCE};

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("bible", 0); }

    /** Mode 0 follows the app, 1 always day, 2 always night. */
    static boolean night(Context c) {
        int m = prefs(c).getInt("mode", 0);
        return Look.retro || m == 2 || (m == 0 && !Look.light);
    }

    static int bg(Context c) { return Look.retro ? Look.RETRO_BG : night(c) ? 0xFF13171A : 0xFFF8FCFF; }
    static int card(Context c) { return Look.retro ? Look.card() : night(c) ? 0xFF263238 : 0xFFE2EDF1; }
    static int text(Context c) { return Look.retro ? Look.RETRO_TEXT : night(c) ? 0xFFBFBFBF : 0xFF444444; }
    static int title(Context c) { return Look.retro ? 0xFF8FA07A : night(c) ? 0xFF90A4AE : 0xFF607D8B; }
    static int divider(Context c) { return Look.retro ? 0xFF4A5842 : night(c) ? 0xFF455A64 : 0xFFC5D5DC; }
    static int pressed(Context c) { return Look.retro ? Look.active() : night(c) ? 0xFF50595E : 0xFFE1ECF2; }
    static int red() { return 0xFFBF360C; }

    /** color 1..8 */
    static int highlight(Context c, int color) { return (night(c) ? HL_NIGHT : HL_DAY)[color - 1]; }
    /** Text on a highlight stays readable in night mode. */
    static int onHighlight(Context c, int color) { return night(c) && color >= 5 ? 0xFF263238 : text(c); }

    static Typeface face(int font) {
        switch (font) {
            case 1: return Typeface.SERIF;
            case 2: return Typeface.MONOSPACE;
            case 3: return Typeface.create("sans-serif-condensed", Typeface.NORMAL);
            case 4: return Typeface.create("casual", Typeface.NORMAL);
            default: return Typeface.SANS_SERIF;
        }
    }

    static int dp(Context c, float v) { return Ui.dp(c, v); }

    static TextView text(Context c, String s, int sp, int color) {
        TextView t = Ui.text(c, s, sp, color, Gravity.START);
        return t;
    }

    static GradientDrawableHolder round(Context c, int color, int r) { return new GradientDrawableHolder(Ui.round(c, color, r)); }

    /** Wrapper only so call sites read well. */
    static final class GradientDrawableHolder {
        final android.graphics.drawable.GradientDrawable d;
        GradientDrawableHolder(android.graphics.drawable.GradientDrawable d) { this.d = d; }
    }

    static android.graphics.drawable.GradientDrawable shape(Context c, int color, int r) { return Ui.round(c, color, r); }

    static View iconBtn(Context c, int res, int tint, Runnable run) {
        ImageView i = Ui.press(new ImageView(c));
        i.setImageResource(res);
        i.setColorFilter(tint);
        int p = dp(c, 13);
        i.setPadding(p, p, p, p);
        if (run != null) i.setOnClickListener(v -> run.run());
        return i;
    }

    static TextView button(Context c, String s, int bg, int fg, Runnable run) {
        TextView t = Ui.press(Ui.text(c, s, 14, fg, Gravity.CENTER));
        t.setTypeface(Look.bold());
        t.setBackground(shape(c, bg, 22));
        t.setPadding(dp(c, 16), dp(c, 11), dp(c, 16), dp(c, 11));
        t.setOnClickListener(v -> run.run());
        return t;
    }

    /** Top bar: back arrow, title, optional extra icons on the right. */
    static LinearLayout header(Context c, String title, Runnable back, View... extras) {
        LinearLayout h = new LinearLayout(c);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(dp(c, 4), dp(c, 4), dp(c, 8), dp(c, 4));
        h.addView(iconBtn(c, R.drawable.ic_back, title(c), back), dp(c, 50), dp(c, 50));
        TextView t = Ui.text(c, title, 20, title(c), Gravity.START);
        t.setTypeface(Look.bold());
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding(dp(c, 4), 0, dp(c, 4), 0);
        h.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        for (View e : extras) h.addView(e, dp(c, 46), dp(c, 46));
        View line = new View(c);
        line.setBackgroundColor(divider(c));
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(h);
        box.addView(line, -1, 1);
        return box;
    }

    static ScrollView scroll(Context c, View content) {
        ScrollView s = new ScrollView(c);
        s.addView(content, -1, -2);
        return s;
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static String date(long ts) {
        Calendar k = Calendar.getInstance();
        k.setTimeInMillis(ts);
        return k.get(Calendar.DAY_OF_MONTH) + " " + MONTHS[k.get(Calendar.MONTH)].substring(0, 3).toLowerCase() + " " + k.get(Calendar.YEAR);
    }

    static String clock(int minutes) { return String.format(java.util.Locale.US, "%02d:%02d", minutes / 60, minutes % 60); }

    /** Today as a day number (days since 1970, in the phone's time zone). */
    static long today() {
        Calendar k = Calendar.getInstance();
        return (k.getTimeInMillis() + k.getTimeZone().getOffset(k.getTimeInMillis())) / 86400000L;
    }

    static Calendar dayToCal(long day) {
        Calendar k = Calendar.getInstance();
        k.setTimeInMillis(day * 86400000L - k.getTimeZone().getOffset(day * 86400000L) + 43200000L);
        return k;
    }

    static void confirm(Activity a, String msg, Runnable yes) {
        new Dlg(a).setMessage(msg).setPositiveButton("ELIMINAR", (d, w) -> yes.run()).setNegativeButton("CANCELAR", null).show();
    }

    /** A full-screen dialog with a stack of screens, so each section can go deeper and come back. */
    static final class Nav {
        final Activity act;
        final Dialog dialog;
        private final FrameLayout holder;
        private final Deque<Supplier<View>> stack = new ArrayDeque<>();

        Nav(Activity a) {
            act = a;
            dialog = new Dialog(a);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            holder = new FrameLayout(a);
            dialog.getWindow().setWindowAnimations(R.style.ScreenAnim);
            holder.setPadding(0, dp(a, 26), 0, 0);
            dialog.setContentView(holder);
            Window w = dialog.getWindow();
            w.setBackgroundDrawable(new ColorDrawable(bg(a)));
            w.setLayout(-1, -1);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            dialog.setOnKeyListener((d, code, ev) -> {
                if (code == KeyEvent.KEYCODE_BACK && ev.getAction() == KeyEvent.ACTION_UP) { back(); return true; }
                return false;
            });
        }

        void open(Supplier<View> first) { push(first); dialog.show(); }

        void push(Supplier<View> s) { stack.push(s); render(); }

        /** Rebuilds the current screen (after data changed). */
        void refresh() { render(); }

        private void render() {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(bg(act)));
            holder.removeAllViews();
            if (!stack.isEmpty()) holder.addView(stack.peek().get(), -1, -1);
        }

        void back() {
            if (stack.size() > 1) { stack.pop(); render(); } else dialog.dismiss();
        }

        void close() { dialog.dismiss(); }
    }

    static void keepOn(Activity a, boolean on) {
        if (on) a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    static void brightness(Activity a) {
        int b = prefs(a).getInt("brightness", -1);
        WindowManager.LayoutParams lp = a.getWindow().getAttributes();
        lp.screenBrightness = b < 0 ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : Math.max(0.03f, b / 100f);
        a.getWindow().setAttributes(lp);
    }


    /** A list row: title, optional second line, optional view on the right. */
    static LinearLayout row(Context c, CharSequence title, CharSequence sub, View right, Runnable click) {
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(c, 18), dp(c, 12), dp(c, 12), dp(c, 12));
        LinearLayout col = column(c);
        TextView t = Ui.text(c, "", 16, text(c), Gravity.START);
        t.setText(title);
        col.addView(t);
        if (sub != null && sub.length() > 0) {
            TextView s = Ui.text(c, "", 13, title(c), Gravity.START);
            s.setText(sub);
            s.setPadding(0, dp(c, 3), 0, 0);
            col.addView(s);
        }
        r.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        if (right != null) r.addView(right);
        if (click != null) {
            r.setClickable(true);
            r.setOnClickListener(v -> click.run());
        }
        return r;
    }

    static View line(Context c) {
        View v = new View(c);
        v.setBackgroundColor(divider(c));
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, 1));
        return v;
    }

    static TextView section(Context c, String s) {
        TextView t = Ui.text(c, s, 13, title(c), Gravity.START);
        t.setTypeface(Look.bold());
        t.setPadding(dp(c, 18), dp(c, 16), dp(c, 18), dp(c, 6));
        return t;
    }

    static TextView empty(Context c, String s) {
        TextView t = Ui.text(c, s, 15, title(c), Gravity.CENTER);
        t.setPadding(dp(c, 30), dp(c, 60), dp(c, 30), dp(c, 30));
        return t;
    }

    /** Asks Android for permission to show notifications (Android 13+), once the person turns one on. */
    static void askNotifications(Activity a) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED)
            a.requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 77);
    }

    static int white() { return Color.WHITE; }
}
