package com.duck.gallery;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.*;

import java.io.File;
import java.text.DateFormat;
import java.util.*;

/**
 * Fast review of what the photo detector found. Blurry or dark photos: one at a time, swipe left to
 * send to the trash, right to keep (or use the big buttons). Duplicates: tap the copies to choose what to keep.
 */
public class ReviewActivity extends Activity {
    private static List<List<File>> groups = new ArrayList<>();
    private static int mode;
    /** Title for modes other than blurry/dark (for example a color search). */
    static String label;

    static void start(Activity a, int mode, List<List<File>> g) {
        ReviewActivity.groups = g;
        ReviewActivity.mode = mode;
        a.startActivity(new Intent(a, ReviewActivity.class));
    }

    private static final int RED = 0xFFE5534B, GREEN = 0xFF3DB26B;

    private final List<File> pending = new ArrayList<>();
    private final ArrayDeque<Object[]> history = new ArrayDeque<>();   // {Boolean deleted, File}
    private final Map<String, Bitmap> loaded = new HashMap<>();
    private int i, deleted, kept;
    private LinearLayout root;
    private FrameLayout card;
    private ImageView photo;
    private TextView keepTag, delTag, counter, info, hint;
    private View undoBtn;
    private boolean busy, zoomed;

    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(Look.background());
        setContentView(root);
        if (groups == null || groups.isEmpty()) { finish(); return; }
        if (mode == 0) showGroup(); else buildSingles();
    }

    /** Sends the chosen photos to the trash (they can be restored from there). */
    @Override protected void onPause() {
        super.onPause();
        flush();
    }

    private void flush() {
        if (pending.isEmpty()) return;
        List<File> go = new ArrayList<>(pending);
        pending.clear();
        history.clear();
        Util.delete(this, go);
        Library.stale = true;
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

    // ------------------------------------------------------------------ blurry and dark: one by one

    private void buildSingles() {
        root.removeAllViews();
        root.addView(header(mode == 1 ? "Fotos borrosas" : mode == 2 || label == null ? "Fotos oscuras" : label));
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
        delTag = tag("ELIMINAR", RED, Gravity.TOP | Gravity.START);
        keepTag = tag("CONSERVAR", GREEN, Gravity.TOP | Gravity.END);
        card.addView(delTag);
        card.addView(keepTag);
        stage.addView(card, -1, -1);
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        card.setOnTouchListener(this::swipe);

        info = Ui.text(this, "", 13, 0xFF999999, Gravity.CENTER);
        info.setPadding(dp(16), dp(4), dp(16), dp(2));
        root.addView(info);
        hint = Ui.text(this, "Desliza ← para eliminar · → para conservar · toca la foto para acercar", 12, 0xFF999999, Gravity.CENTER);
        hint.setPadding(dp(16), 0, dp(16), dp(8));
        root.addView(hint);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(0, dp(4), 0, dp(18));
        bar.addView(round(R.drawable.ic_trash, RED, 72, () -> decide(true)));
        undoBtn = round(R.drawable.ic_undo, Look.active(), 48, this::undo);
        undoBtn.setAlpha(0.35f);
        LinearLayout.LayoutParams ul = new LinearLayout.LayoutParams(dp(48), dp(48));
        ul.setMargins(dp(26), 0, dp(26), 0);
        bar.addView(undoBtn, ul);
        bar.addView(round(R.drawable.ic_check, GREEN, 72, () -> decide(false)));
        root.addView(bar);
        showCurrent(0);
    }

    private TextView tag(String s, int color, int gravity) {
        TextView t = Ui.text(this, s, 20, color, Gravity.CENTER);
        t.setTypeface(Look.bold());
        t.setBackground(Ui.round(this, 0xE6FFFFFF, 14));
        t.setPadding(dp(14), dp(6), dp(14), dp(6));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, gravity);
        lp.setMargins(dp(18), dp(18), dp(18), dp(18));
        t.setLayoutParams(lp);
        t.setAlpha(0f);
        return t;
    }

    private View round(int icon, int color, int size, Runnable run) {
        ImageView v = Ui.press(new ImageView(this));
        v.setImageResource(icon);
        v.setColorFilter(color == Look.active() ? Look.text() : Color.WHITE);
        int p = dp(size / 3.2f);
        v.setPadding(p, p, p, p);
        v.setBackground(Ui.round(this, color, size));
        v.setElevation(dp(4));
        v.setOnClickListener(x -> run.run());
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        return v;
    }

    private File file(int n) { return groups.get(n).get(0); }

    private Bitmap bitmapFor(File f) { return loaded.get(f.getPath()); }

    private void fetch(int n) {
        if (n >= groups.size()) return;
        final File f = file(n);
        if (loaded.containsKey(f.getPath())) return;
        new Thread(() -> {
            Bitmap b = Util.load(f, 1600);
            if (b == null) return;
            runOnUiThread(() -> {
                loaded.put(f.getPath(), b);
                if (!isDestroyed() && i < groups.size() && file(i).equals(f) && photo.getDrawable() == null) photo.setImageBitmap(b);
            });
        }).start();
    }

    /** Shows photo number i. enter: -1 comes from the left, 1 from the right, 0 grows in place. */
    private void showCurrent(int enter) {
        busy = false;
        zoomed = false;
        photo.setScaleX(1f);
        photo.setScaleY(1f);
        if (i >= groups.size()) { done(); return; }
        File f = file(i);
        counter.setText((i + 1) + " / " + groups.size());
        info.setText(f.getName() + " · " + Formatter.formatFileSize(this, f.length()) + " · " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(f.lastModified())));
        Bitmap b = bitmapFor(f);
        photo.setImageBitmap(b);
        if (b == null) fetch(i);
        fetch(i + 1);
        fetch(i + 2);
        // free pictures far behind
        if (i > 3) loaded.remove(file(i - 4).getPath());
        undoBtn.setAlpha(history.isEmpty() ? 0.35f : 1f);
        card.setRotation(0f);
        delTag.setAlpha(0f);
        keepTag.setAlpha(0f);
        card.setTranslationX(enter * card.getWidth() * 0.6f);
        card.setAlpha(enter == 0 ? 0f : 0.2f);
        card.setScaleX(enter == 0 ? 0.92f : 1f);
        card.setScaleY(enter == 0 ? 0.92f : 1f);
        card.animate().translationX(0).alpha(1f).scaleX(1f).scaleY(1f).setDuration(200).start();
    }

    private float downX, downY, startTx;
    private VelocityTracker vt;
    private boolean dragging;

    private boolean swipe(View v, MotionEvent e) {
        if (busy) return true;
        float w = Math.max(1, card.getWidth());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getRawX();
                downY = e.getRawY();
                dragging = false;
                vt = VelocityTracker.obtain();
                vt.addMovement(e);
                return true;
            case MotionEvent.ACTION_MOVE: {
                vt.addMovement(e);
                float dx = e.getRawX() - downX;
                if (!dragging && Math.abs(dx) > dp(10) && Math.abs(dx) > Math.abs(e.getRawY() - downY)) dragging = true;
                dx *= Look.sens;
                if (dragging) {
                    card.setTranslationX(dx);
                    card.setRotation(dx / w * 12f);
                    float k = Math.min(1f, Math.abs(dx) / (w * 0.3f));
                    delTag.setAlpha(dx < 0 ? k : 0f);
                    keepTag.setAlpha(dx > 0 ? k : 0f);
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                vt.computeCurrentVelocity(1000);
                float vx = vt.getXVelocity(), dx = (e.getRawX() - downX) * Look.sens;
                vt.recycle();
                vt = null;
                if (!dragging) {
                    if (e.getActionMasked() == MotionEvent.ACTION_UP) toggleZoom();
                    return true;
                }
                if (Math.abs(dx) > w * 0.3f || Math.abs(vx) > 1400 / Look.sens && Math.abs(dx) > dp(40)) decide(Math.abs(dx) > w * 0.3f ? dx < 0 : vx < 0);
                else {
                    card.animate().translationX(0).rotation(0).setDuration(180).start();
                    delTag.animate().alpha(0f).setDuration(120).start();
                    keepTag.animate().alpha(0f).setDuration(120).start();
                }
                return true;
            }
        }
        return true;
    }

    private void toggleZoom() {
        zoomed = !zoomed;
        photo.animate().scaleX(zoomed ? 2.6f : 1f).scaleY(zoomed ? 2.6f : 1f).setDuration(220).start();
    }

    private void decide(boolean delete) {
        if (busy || i >= groups.size()) return;
        busy = true;
        final File f = file(i);
        history.push(new Object[]{delete, f});
        if (delete) { pending.add(f); deleted++; } else kept++;
        delTag.animate().alpha(delete ? 1f : 0f).setDuration(80).start();
        keepTag.animate().alpha(delete ? 0f : 1f).setDuration(80).start();
        card.animate().translationX((delete ? -1 : 1) * card.getWidth() * 1.2f).rotation((delete ? -1 : 1) * 14f).alpha(0f).setDuration(210)
                .withEndAction(() -> { i++; showCurrent(0); }).start();
    }

    private void undo() {
        if (busy || history.isEmpty()) return;
        Object[] last = history.pop();
        boolean wasDelete = (Boolean) last[0];
        if (wasDelete) { pending.remove((File) last[1]); deleted--; } else kept--;
        i = Math.max(0, i - 1);
        showCurrent(wasDelete ? -1 : 1);
    }

    private void done() {
        root.removeAllViews();
        root.addView(header(mode == 1 ? "Fotos borrosas" : mode == 2 ? "Fotos oscuras" : mode == 3 && label != null ? label : "Duplicadas"));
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
        String s = deleted + (deleted == 1 ? " enviada" : " enviadas") + " a la papelera · " + kept + (kept == 1 ? " conservada" : " conservadas");
        c.addView(Ui.text(this, mode == 0 ? deleted + " copias enviadas a la papelera" : s, 15, 0xFF999999, Gravity.CENTER));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(26);
        c.addView(Ui.pill(this, "Terminar", this::finish), lp);
        c.setAlpha(0f);
        c.setScaleX(0.9f);
        c.setScaleY(0.9f);
        root.addView(c, new LinearLayout.LayoutParams(-1, 0, 1));
        c.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260).start();
        undoBtn = null;
    }

    // ------------------------------------------------------------------ duplicates: choose what to keep in each group

    private boolean[] drop;

    private void showGroup() {
        root.removeAllViews();
        if (i >= groups.size()) { done(); return; }
        root.addView(header("Fotos duplicadas"));
        counter.setText("Grupo " + (i + 1) + " / " + groups.size());
        final List<File> g = groups.get(i);
        drop = new boolean[g.size()];
        for (int k = 1; k < drop.length; k++) drop[k] = true;
        TextView sub = Ui.text(this, "Toca una foto para cambiar entre conservar y eliminar", 13, 0xFF999999, Gravity.CENTER);
        sub.setPadding(dp(16), dp(2), dp(16), dp(6));
        root.addView(sub);
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(8), 0, dp(8), dp(8));
        final TextView apply = Ui.pill(this, "", () -> { });
        final List<View> badges = new ArrayList<>();
        LinearLayout row = null;
        for (int k = 0; k < g.size(); k++) {
            if (k % 2 == 0) { row = new LinearLayout(this); col.addView(row); }
            final int idx = k;
            FrameLayout tile = Ui.press(new FrameLayout(this));
            tile.setBackground(Ui.round(this, Look.card(), 20));
            ImageView im = new ImageView(this);
            im.setScaleType(ImageView.ScaleType.CENTER_CROP);
            im.setClipToOutline(true);
            im.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override public void getOutline(View v, android.graphics.Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(20)); }
            });
            tile.addView(im, -1, -1);
            Thumbs.load(im, g.get(k), g.get(k).lastModified(), 700);
            TextView badge = Ui.text(this, "", 12, Color.WHITE, Gravity.CENTER);
            badge.setTypeface(Look.bold());
            badge.setPadding(dp(10), dp(5), dp(10), dp(5));
            FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
            bl.setMargins(dp(10), dp(10), 0, 0);
            tile.addView(badge, bl);
            TextView meta = Ui.text(this, Formatter.formatFileSize(this, g.get(k).length()) + " · " + g.get(k).getParentFile().getName(), 11, Color.WHITE, Gravity.START);
            meta.setBackgroundColor(0x88000000);
            meta.setPadding(dp(10), dp(4), dp(10), dp(4));
            meta.setSingleLine();
            tile.addView(meta, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
            badges.add(badge);
            tile.setOnClickListener(v -> {
                int keep = 0;
                for (boolean d : drop) if (!d) keep++;
                if (!drop[idx] && keep <= 1) { Util.toast(this, "Conserva al menos una"); return; }
                drop[idx] = !drop[idx];
                paintGroup(badges, apply, g);
                badge.setScaleX(1.3f);
                badge.setScaleY(1.3f);
                badge.animate().scaleX(1f).scaleY(1f).setDuration(160).start();
            });
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, dp(210), 1);
            tl.setMargins(dp(5), dp(5), dp(5), dp(5));
            row.addView(tile, tl);
        }
        if (g.size() % 2 == 1) row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        sv.addView(col, -1, -2);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(12), dp(6), dp(12), dp(14));
        TextView skip = Ui.press(Ui.text(this, "Omitir", 15, Look.text(), Gravity.CENTER));
        skip.setBackground(Ui.round(this, Look.card(), 28));
        skip.setPadding(dp(24), dp(12), dp(24), dp(12));
        skip.setOnClickListener(v -> { i++; showGroup(); });
        bar.addView(skip);
        apply.setOnClickListener(v -> {
            List<File> go = new ArrayList<>();
            for (int k = 0; k < g.size(); k++) if (drop[k]) go.add(g.get(k));
            Util.delete(this, go);
            Library.stale = true;
            deleted += go.size();
            i++;
            showGroup();
        });
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(0, -2, 1);
        al.leftMargin = dp(10);
        bar.addView(apply, al);
        root.addView(bar);
        paintGroup(badges, apply, g);
        col.setAlpha(0f);
        col.animate().alpha(1f).setDuration(220).start();
    }

    private void paintGroup(List<View> badges, TextView apply, List<File> g) {
        int n = 0;
        for (int k = 0; k < badges.size(); k++) {
            TextView b = (TextView) badges.get(k);
            b.setText(drop[k] ? "ELIMINAR" : "CONSERVAR");
            b.setBackground(Ui.round(this, drop[k] ? RED : GREEN, 12));
            if (drop[k]) n++;
        }
        apply.setText("Eliminar " + n + (n == 1 ? " y seguir" : " y seguir"));
    }

    @Override public void onBackPressed() { finish(); }
}
