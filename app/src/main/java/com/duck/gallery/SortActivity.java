package com.duck.gallery;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.*;

import java.io.File;
import java.util.*;

/**
 * Sorts photos into two albums by swiping: left sends to the left album, right to the right album,
 * double tap keeps the photo where it is.
 */
public class SortActivity extends Activity {
    private static final int BLUE = 0xFF3B82F6, GREEN = 0xFF3DB26B, GRAY = 0xFF8A8F98;

    private File src, left, right;
    private List<File> files = new ArrayList<>();
    private final List<Object[]> pending = new ArrayList<>();          // {File, File destDir}
    private final ArrayDeque<Object[]> history = new ArrayDeque<>();   // {File, Integer action 0 left 1 right 2 stay}
    private final Map<String, Bitmap> loaded = new HashMap<>();
    private int i, toLeft, toRight, stayed;
    private LinearLayout root;
    private FrameLayout card;
    private ImageView photo;
    private TextView leftTag, rightTag, stayTag, counter, info;
    private View undoBtn;
    private boolean busy;

    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(Look.background());
        setContentView(root);
        String s = getIntent().getStringExtra("src");
        if (s != null) src = new File(s);
        setup();
    }

    @Override protected void onPause() {
        super.onPause();
        flush();
    }

    private void flush() {
        if (pending.isEmpty()) return;
        List<Object[]> go = new ArrayList<>(pending);
        pending.clear();
        history.clear();
        final Activity a = this;
        new Thread(() -> {
            List<File> touched = new ArrayList<>();
            for (Object[] p : go) {
                File f = (File) p[0], dir = (File) p[1];
                try {
                    if (!dir.exists()) dir.mkdirs();
                    File t = Util.unique(dir, f.getName());
                    if (Util.rename(f, t)) { touched.add(t); touched.add(f); }
                } catch (Exception ignored) { }
            }
            if (!touched.isEmpty()) Util.scan(getApplicationContext(), touched.toArray(new File[0]));
            Library.stale = true;
        }).start();
    }

    private View header(String title) {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(dp(4), dp(6), dp(16), dp(2));
        h.addView(Ui.icon(this, R.drawable.ic_close, this::finish), dp(48), dp(48));
        TextView t = Ui.text(this, title, 20, Look.text(), Gravity.START);
        t.setTypeface(Look.bold());
        h.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        counter = Ui.text(this, "", 14, 0xFF999999, Gravity.END);
        h.addView(counter);
        return h;
    }

    // ------------------------------------------------------------------ setup

    private void setup() {
        root.removeAllViews();
        root.addView(header("Ordenar en dos álbumes"));
        counter.setText("");
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(10), dp(16), dp(10));
        TextView t = Ui.text(this, "Elige de qué álbum salen las fotos y a cuáles dos álbumes las vas a mandar. Desliza a la izquierda o a la derecha; con doble toque la foto se queda donde está.", 14, 0xFF999999, Gravity.START);
        t.setPadding(0, 0, 0, dp(14));
        c.addView(t);
        c.addView(slot("Origen (de aquí salen las fotos)", src, f -> src = f, 0));
        c.addView(slot("← Izquierda", left, f -> left = f, 1));
        c.addView(slot("Derecha →", right, f -> right = f, 2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(18);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        c.addView(Ui.pill(this, "Empezar", this::begin), lp);
        root.addView(c, -1, -2);
    }

    private interface Setter { void set(File f); }

    private View slot(String label, File cur, Setter set, int kind) {
        LinearLayout row = Ui.press(new LinearLayout(this));
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackground(Ui.round(this, Look.card(), 18));
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView l = Ui.text(this, label, 12, 0xFF999999, Gravity.START);
        TextView v = Ui.text(this, cur == null ? "Toca para elegir" : cur.getName(), 17, cur == null ? 0xFF999999 : Look.text(), Gravity.START);
        v.setTypeface(Look.bold());
        row.addView(l);
        row.addView(v);
        row.setOnClickListener(x -> MovePicker.pick(this, label.replace("← ", "").replace(" →", ""), d -> {
            set.set(d);
            setup();
        }));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(10);
        row.setLayoutParams(lp);
        return row;
    }

    private void begin() {
        if (src == null || left == null || right == null) { Util.toast(this, "Elige los tres álbumes"); return; }
        if (left.equals(right)) { Util.toast(this, "Izquierda y derecha deben ser distintos"); return; }
        files = new ArrayList<>();
        for (File f : Util.media(src)) if (!PhotoLock.is(f)) files.add(f);
        if (files.isEmpty()) { Util.toast(this, "El álbum de origen no tiene fotos ni videos"); return; }
        Collections.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        i = 0; toLeft = toRight = stayed = 0;
        loaded.clear();
        history.clear();
        build();
    }

    // ------------------------------------------------------------------ swipe screen

    private void build() {
        root.removeAllViews();
        root.addView(header("Ordenar"));
        FrameLayout stage = new FrameLayout(this);
        stage.setPadding(dp(14), dp(6), dp(14), dp(6));
        card = new FrameLayout(this);
        card.setBackground(Ui.round(this, Look.card(), 26));
        card.setClipChildren(true);
        card.setClipToOutline(true);
        card.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(26)); }
        });
        photo = new ImageView(this);
        photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        card.addView(photo, -1, -1);
        leftTag = tag("← " + left.getName(), BLUE, Gravity.TOP | Gravity.START);
        rightTag = tag(right.getName() + " →", GREEN, Gravity.TOP | Gravity.END);
        stayTag = tag("SE QUEDA", GRAY, Gravity.CENTER);
        card.addView(leftTag);
        card.addView(rightTag);
        card.addView(stayTag);
        stage.addView(card, -1, -1);
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));

        final GestureDetector gd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onDoubleTap(MotionEvent e) { decide(2); return true; }
        });
        card.setOnTouchListener((v, e) -> {
            if (busy) return true;
            gd.onTouchEvent(e);
            return swipe(e);
        });

        info = Ui.text(this, "", 13, 0xFF999999, Gravity.CENTER);
        info.setPadding(dp(16), dp(4), dp(16), dp(2));
        root.addView(info);
        TextView hint = Ui.text(this, "Desliza ← o → para mover · doble toque para dejarla aquí", 12, 0xFF999999, Gravity.CENTER);
        hint.setPadding(dp(16), 0, dp(16), dp(8));
        root.addView(hint);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(10), dp(4), dp(10), dp(18));
        bar.addView(button(left.getName(), BLUE, () -> decide(0)), new LinearLayout.LayoutParams(0, dp(52), 1));
        undoBtn = Ui.press(new ImageView(this));
        ((ImageView) undoBtn).setImageResource(R.drawable.ic_undo);
        ((ImageView) undoBtn).setColorFilter(Look.text());
        int p = dp(12);
        undoBtn.setPadding(p, p, p, p);
        undoBtn.setBackground(Ui.round(this, Look.card(), 48));
        undoBtn.setOnClickListener(x -> undo());
        LinearLayout.LayoutParams ul = new LinearLayout.LayoutParams(dp(48), dp(48));
        ul.setMargins(dp(8), 0, dp(8), 0);
        bar.addView(undoBtn, ul);
        bar.addView(button(right.getName(), GREEN, () -> decide(1)), new LinearLayout.LayoutParams(0, dp(52), 1));
        root.addView(bar);
        showCurrent(0);
    }

    private TextView button(String label, int color, Runnable run) {
        TextView b = Ui.press(Ui.text(this, label, 14, Color.WHITE, Gravity.CENTER));
        b.setTypeface(Look.bold());
        b.setSingleLine();
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setBackground(Ui.round(this, color, 26));
        b.setOnClickListener(x -> run.run());
        return b;
    }

    private TextView tag(String s, int color, int gravity) {
        TextView t = Ui.text(this, s, 18, color, Gravity.CENTER);
        t.setTypeface(Look.bold());
        t.setSingleLine();
        t.setMaxWidth(dp(190));
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setBackground(Ui.round(this, 0xE6FFFFFF, 14));
        t.setPadding(dp(14), dp(6), dp(14), dp(6));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, gravity);
        lp.setMargins(dp(18), dp(18), dp(18), dp(18));
        t.setLayoutParams(lp);
        t.setAlpha(0f);
        return t;
    }

    private void fetch(int n) {
        if (n >= files.size()) return;
        final File f = files.get(n);
        if (loaded.containsKey(f.getPath())) return;
        new Thread(() -> {
            Bitmap b = Util.load(f, 1600);
            if (b == null) return;
            runOnUiThread(() -> {
                loaded.put(f.getPath(), b);
                if (!isDestroyed() && i < files.size() && files.get(i).equals(f) && photo.getDrawable() == null) photo.setImageBitmap(b);
            });
        }).start();
    }

    private void showCurrent(int enter) {
        busy = false;
        if (i >= files.size()) { done(); return; }
        File f = files.get(i);
        counter.setText((i + 1) + " / " + files.size());
        info.setText(f.getName());
        Bitmap b = loaded.get(f.getPath());
        photo.setImageBitmap(b);
        if (b == null) fetch(i);
        fetch(i + 1);
        fetch(i + 2);
        if (i > 3) loaded.remove(files.get(i - 4).getPath());
        undoBtn.setAlpha(history.isEmpty() ? 0.35f : 1f);
        card.setRotation(0f);
        leftTag.setAlpha(0f);
        rightTag.setAlpha(0f);
        stayTag.setAlpha(0f);
        card.setTranslationX(enter * card.getWidth() * 0.6f);
        card.setAlpha(enter == 0 ? 0f : 0.2f);
        card.setScaleX(enter == 0 ? 0.92f : 1f);
        card.setScaleY(enter == 0 ? 0.92f : 1f);
        card.animate().translationX(0).alpha(1f).scaleX(1f).scaleY(1f).setDuration(200).start();
    }

    private float downX, downY;
    private VelocityTracker vt;
    private boolean dragging;

    private boolean swipe(MotionEvent e) {
        float w = Math.max(1, card.getWidth());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getRawX();
                downY = e.getRawY();
                dragging = false;
                if (vt != null) vt.recycle();
                vt = VelocityTracker.obtain();
                vt.addMovement(e);
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (vt == null) return true;
                vt.addMovement(e);
                float dx = e.getRawX() - downX;
                if (!dragging && Math.abs(dx) > dp(10) && Math.abs(dx) > Math.abs(e.getRawY() - downY)) dragging = true;
                if (dragging) {
                    card.setTranslationX(dx);
                    card.setRotation(dx / w * 12f);
                    float k = Math.min(1f, Math.abs(dx) / (w * 0.3f));
                    leftTag.setAlpha(dx < 0 ? k : 0f);
                    rightTag.setAlpha(dx > 0 ? k : 0f);
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (vt == null) return true;
                vt.computeCurrentVelocity(1000);
                float vx = vt.getXVelocity(), dx = e.getRawX() - downX;
                vt.recycle();
                vt = null;
                if (!dragging) return true;
                if (Math.abs(dx) > w * 0.3f || Math.abs(vx) > 1400 && Math.abs(dx) > dp(40)) {
                    boolean goLeft = Math.abs(dx) > w * 0.3f ? dx < 0 : vx < 0;
                    decide(goLeft ? 0 : 1);
                } else {
                    card.animate().translationX(0).rotation(0).setDuration(180).start();
                    leftTag.animate().alpha(0f).setDuration(120).start();
                    rightTag.animate().alpha(0f).setDuration(120).start();
                }
                return true;
            }
        }
        return true;
    }

    /** action: 0 left album, 1 right album, 2 stays. */
    private void decide(int action) {
        if (busy || i >= files.size()) return;
        busy = true;
        final File f = files.get(i);
        history.push(new Object[]{f, action});
        if (action == 0) { pending.add(new Object[]{f, left}); toLeft++; }
        else if (action == 1) { pending.add(new Object[]{f, right}); toRight++; }
        else stayed++;
        leftTag.animate().alpha(action == 0 ? 1f : 0f).setDuration(80).start();
        rightTag.animate().alpha(action == 1 ? 1f : 0f).setDuration(80).start();
        stayTag.animate().alpha(action == 2 ? 1f : 0f).setDuration(80).start();
        if (action == 2) {
            card.animate().scaleX(0.9f).scaleY(0.9f).alpha(0f).setDuration(200).withEndAction(() -> { i++; showCurrent(0); }).start();
        } else {
            int s = action == 0 ? -1 : 1;
            card.animate().translationX(s * card.getWidth() * 1.2f).rotation(s * 14f).alpha(0f).setDuration(210)
                    .withEndAction(() -> { i++; showCurrent(0); }).start();
        }
    }

    private void undo() {
        if (busy || history.isEmpty()) return;
        Object[] last = history.pop();
        File f = (File) last[0];
        int a = (Integer) last[1];
        if (a == 2) stayed--;
        else {
            for (int k = pending.size() - 1; k >= 0; k--) if (pending.get(k)[0].equals(f)) { pending.remove(k); break; }
            if (a == 0) toLeft--; else toRight--;
        }
        i = Math.max(0, i - 1);
        showCurrent(a == 0 ? -1 : 1);
    }

    private void done() {
        root.removeAllViews();
        root.addView(header("Ordenar"));
        counter.setText("");
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER);
        ImageView ok = new ImageView(this);
        ok.setImageResource(R.drawable.ic_check);
        ok.setColorFilter(Color.WHITE);
        int p = dp(26);
        ok.setPadding(p, p, p, p);
        ok.setBackground(Ui.round(this, GREEN, 60));
        c.addView(ok, dp(96), dp(96));
        TextView t = Ui.text(this, "¡Listo!", 26, Look.text(), Gravity.CENTER);
        t.setTypeface(Look.bold());
        t.setPadding(0, dp(18), 0, dp(6));
        c.addView(t);
        c.addView(Ui.text(this, toLeft + " a " + left.getName() + " · " + toRight + " a " + right.getName() + " · " + stayed + " se quedaron", 15, 0xFF999999, Gravity.CENTER));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(26);
        c.addView(Ui.pill(this, "Terminar", this::finish), lp);
        root.addView(c, new LinearLayout.LayoutParams(-1, 0, 1));
        undoBtn = null;
    }
}
