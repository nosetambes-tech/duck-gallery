package com.duck.gallery;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Full-screen slideshow: photos fade into each other. Tap to pause, change speed or leave. */
public class SlideshowActivity extends Activity {
    static List<File> pool;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private List<File> files = new ArrayList<>();
    private ImageView front, back;
    private LinearLayout controls;
    private TextView counter, pauseLabel;
    private int at = -1;
    private boolean paused;
    private long delay = 3500;
    private int token;

    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (pool == null || pool.isEmpty()) { finish(); return; }
        files = new ArrayList<>(pool);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        back = new ImageView(this);
        front = new ImageView(this);
        for (ImageView v : new ImageView[]{back, front}) {
            v.setScaleType(ImageView.ScaleType.FIT_CENTER);
            root.addView(v, -1, -1);
        }
        back.setAlpha(0f);
        counter = Ui.text(this, "", 13, Color.WHITE, Gravity.CENTER);
        counter.setBackground(Ui.round(this, 0x99000000, 16));
        counter.setPadding(dp(12), dp(5), dp(12), dp(5));
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        cl.topMargin = dp(36);
        root.addView(counter, cl);
        controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        controls.setBackground(Ui.round(this, 0xCC222224, 30));
        controls.setPadding(dp(8), dp(4), dp(8), dp(4));
        controls.addView(control(R.drawable.ic_prev, "Anterior", () -> step(-1)), new LinearLayout.LayoutParams(dp(78), dp(58)));
        View p = control(R.drawable.ic_pause, "Pausa", () -> { paused = !paused; update(); if (!paused) schedule(); });
        pauseLabel = (TextView) ((LinearLayout) p).getChildAt(1);
        controls.addView(p, new LinearLayout.LayoutParams(dp(78), dp(58)));
        controls.addView(control(R.drawable.ic_next, "Siguiente", () -> step(1)), new LinearLayout.LayoutParams(dp(78), dp(58)));
        controls.addView(control(R.drawable.ic_speed, "Velocidad", () -> {
            delay = delay > 5000 ? 2000 : delay > 3000 ? 7000 : 3500;
            Util.toast(this, "Cada " + (delay / 1000) + " s");
        }), new LinearLayout.LayoutParams(dp(78), dp(58)));
        controls.addView(control(R.drawable.ic_close, "Salir", this::finish), new LinearLayout.LayoutParams(dp(78), dp(58)));
        FrameLayout.LayoutParams ll = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        ll.bottomMargin = dp(28);
        root.addView(controls, ll);
        controls.setVisibility(View.GONE);
        root.setOnClickListener(v -> controls.setVisibility(controls.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        setContentView(root);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        step(1);
    }

    private View control(int icon, String label, Runnable run) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(Color.WHITE);
        l.addView(i, dp(26), dp(26));
        l.addView(Ui.text(this, label, 10, Color.WHITE, Gravity.CENTER));
        l.setOnClickListener(v -> run.run());
        return l;
    }

    private void update() {
        pauseLabel.setText(paused ? "Seguir" : "Pausa");
        ((ImageView) ((LinearLayout) pauseLabel.getParent()).getChildAt(0)).setImageResource(paused ? R.drawable.ic_play : R.drawable.ic_pause);
    }

    private void step(int by) {
        at = (at + by + files.size()) % files.size();
        final int mine = ++token, shown = at;
        counter.setText((at + 1) + " / " + files.size());
        loader.execute(() -> {
            Bitmap bmp = Util.load(files.get(shown), 1800);
            ui.post(() -> {
                if (isDestroyed() || mine != token) return;
                if (bmp == null) { if (!paused) step(1); return; }
                back.setImageBitmap(bmp);
                back.animate().alpha(1f).setDuration(450).withEndAction(() -> {
                    front.setImageBitmap(bmp);
                    back.setAlpha(0f);
                }).start();
                schedule();
            });
        });
    }

    private void schedule() {
        ui.removeCallbacksAndMessages(null);
        if (paused) return;
        final int mine = token;
        ui.postDelayed(() -> { if (mine == token && !paused) step(1); }, delay);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
        loader.shutdownNow();
    }
}
