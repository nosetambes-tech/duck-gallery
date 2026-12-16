package com.duck.gallery;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** Runs a long job off the main thread behind a progress window with a Cancel button. */
final class Work {
    private Work() { }

    interface Job { void run(Archives.Progress p) throws Exception; }
    interface Done { void done(Exception error); }
    interface Secret { void got(char[] password); }

    static String message(Exception e) {
        if (e instanceof Archives.Failure) return e.getMessage();
        String m = e.getMessage();
        return m == null || m.isEmpty() ? "Ocurrió un error inesperado" : m;
    }

    static void run(Activity a, String title, Job job, Done done) {
        final float dp = a.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.round(a, Look.dialog(), 28));
        box.setPadding((int) (24 * dp), (int) (22 * dp), (int) (24 * dp), (int) (8 * dp));
        TextView head = Ui.text(a, title, 20, Look.text(), Gravity.START);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(head);
        TextView name = Ui.text(a, "Preparando…", 14, 0xFF999999, Gravity.START);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        name.setPadding(0, (int) (10 * dp), 0, (int) (10 * dp));
        box.addView(name);
        ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setIndeterminate(true);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
        bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
        box.addView(bar, new LinearLayout.LayoutParams(-1, (int) (12 * dp)));
        TextView pct = Ui.text(a, "", 13, Look.text(), Gravity.END);
        pct.setPadding(0, (int) (6 * dp), 0, 0);
        box.addView(pct);
        TextView cancel = Ui.text(a, "Cancelar", 16, Ui.BLUE, Gravity.CENTER);
        cancel.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(cancel, new LinearLayout.LayoutParams(-1, (int) (52 * dp)));

        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(box);
        dialog.setCancelable(false);
        Window w = dialog.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        final boolean[] stop = {false};
        final long[] state = new long[2];
        final String[] shown = {""};
        final boolean[] queued = {false};
        Handler ui = new Handler(Looper.getMainLooper());
        Runnable paint = () -> {
            queued[0] = false;
            name.setText(stop[0] ? "Cancelando…" : shown[0]);
            if (state[1] > 0) {
                int v = (int) Math.min(1000, state[0] * 1000 / state[1]);
                if (bar.isIndeterminate()) bar.setIndeterminate(false);
                bar.setProgress(v);
                pct.setText(v / 10 + " %");
            }
        };
        Archives.Progress p = new Archives.Progress() {
            public void step(long d, long t, String n) {
                state[0] = d;
                state[1] = t;
                shown[0] = n == null ? "" : n;
                synchronized (queued) {
                    if (queued[0]) return;
                    queued[0] = true;
                }
                ui.postDelayed(paint, 100);
            }
            public boolean cancelled() { return stop[0]; }
        };
        cancel.setOnClickListener(v -> {
            stop[0] = true;
            cancel.setEnabled(false);
            cancel.setAlpha(0.4f);
            name.setText("Cancelando…");
        });
        dialog.show();
        w.setLayout((int) (a.getResources().getDisplayMetrics().widthPixels - 40 * dp), -2);

        new Thread(() -> {
            Exception error = null;
            try {
                job.run(p);
                if (stop[0]) error = new Archives.Cancelled();
            } catch (Exception e) {
                error = stop[0] && !(e instanceof Archives.Password) ? new Archives.Cancelled() : e;
            } catch (OutOfMemoryError e) {
                error = new Archives.Failure("No hay memoria suficiente para esta operación");
            } catch (Throwable t) {
                error = new Exception(t.toString());
            }
            final Exception result = error;
            ui.post(() -> {
                ui.removeCallbacks(paint);
                try { dialog.dismiss(); } catch (RuntimeException ignored) { }
                if (!a.isDestroyed()) done.done(result);
            });
        }, "work").start();
    }

    static void password(Activity a, String title, boolean wrong, Secret ok) {
        final float dp = a.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.round(a, Look.dialog(), 28));
        box.setPadding((int) (24 * dp), (int) (24 * dp), (int) (24 * dp), (int) (8 * dp));
        TextView head = Ui.text(a, title, 20, Look.text(), Gravity.START);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(head);
        TextView d = Ui.text(a, wrong ? "La contraseña no es correcta. Inténtalo otra vez."
                : "Este archivo está protegido. Escribe la contraseña.", 14, wrong ? 0xFFE0434B : Look.text(), Gravity.START);
        d.setPadding(0, (int) (8 * dp), 0, 0);
        box.addView(d);
        EditText e = new EditText(a);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        e.setSingleLine(true);
        e.setHint("Contraseña");
        e.setTextColor(Look.text());
        e.setHintTextColor(0xFF888888);
        e.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, (int) (16 * dp), 0, (int) (10 * dp));
        box.addView(e, lp);
        LinearLayout row = new LinearLayout(a);
        TextView no = Ui.text(a, "Cancelar", 16, Look.text(), Gravity.CENTER);
        TextView yes = Ui.text(a, "Aceptar", 16, Ui.BLUE, Gravity.CENTER);
        yes.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(no, new LinearLayout.LayoutParams(0, (int) (52 * dp), 1));
        row.addView(yes, new LinearLayout.LayoutParams(0, (int) (52 * dp), 1));
        box.addView(row);
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(box);
        Window w = dialog.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        no.setOnClickListener(v -> dialog.dismiss());
        yes.setOnClickListener(v -> {
            if (e.length() == 0) { Util.toast(a, "Escribe la contraseña"); return; }
            char[] pw = new char[e.length()];
            e.getText().getChars(0, pw.length, pw, 0);
            dialog.dismiss();
            ok.got(pw);
        });
        dialog.show();
        w.setLayout((int) (a.getResources().getDisplayMetrics().widthPixels - 40 * dp), -2);
        e.requestFocus();
    }

    /** Plain message window for errors and results. */
    static void say(Activity a, String title, String text) {
        new android.app.AlertDialog.Builder(a).setTitle(title).setMessage(text).setPositiveButton("Aceptar", null).show();
    }
}
