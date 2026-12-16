package com.duck.gallery;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;

import java.io.File;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Quick clean-up of one album: photos come one by one, swipe left to mark for deletion, right to keep.
 * At the end a review screen lists what was marked, and only then anything is removed.
 */
public class SwipeCleanActivity extends Activity {
    private static final int PENDING = 0, DELETE = 1, KEEP = 2;
    private static final int RED = 0xFFE0434B, GREEN = 0xFF2FB36B, GOLD = 0xFFF2B01E, TEAL = 0xFF2BB3A3;

    private File dir;
    private List<File> files;
    private int[] state;
    private int cur;
    private final ArrayDeque<Integer> history = new ArrayDeque<>();
    private final ExecutorService loader = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> cache = new LruCache<>(5);

    private FrameLayout root, card;
    private ImageView photo, play;
    private TextView stampDelete, stampKeep, title, sizeChip, review, counter;
    private LinearLayout strip;
    private View reviewView;
    private boolean reviewing, animating;
    private final Set<File> unchecked = new HashSet<>();

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        String p = getIntent().getStringExtra("dir");
        dir = p == null ? null : new File(p);
        if (dir == null || !dir.isDirectory()) { finish(); return; }
        files = Util.media(dir);
        if (files.isEmpty()) { Util.toast(this, "Este álbum no tiene fotos ni videos"); finish(); return; }
        state = new int[files.size()];

        root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(Look.background());
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        root.addView(page, -1, -1);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(8), dp(8), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, this::back), dp(52), dp(52));
        title = Ui.text(this, dir.getName(), 20, Look.text(), Gravity.START);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setMaxLines(1);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setPadding(dp(6), 0, dp(6), 0);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        review = Ui.text(this, "Revisar", 16, TEAL, Gravity.CENTER);
        review.setTypeface(Typeface.DEFAULT_BOLD);
        review.setPadding(dp(14), dp(10), dp(14), dp(10));
        review.setOnClickListener(v -> showReview());
        top.addView(review);
        page.addView(top, -1, dp(60));

        strip = new LinearLayout(this);
        strip.setPadding(dp(12), dp(8), 0, dp(8));
        page.addView(strip, new LinearLayout.LayoutParams(-1, dp(84)));

        LinearLayout info = new LinearLayout(this);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setPadding(dp(12), dp(2), dp(12), dp(8));
        ImageView i = Ui.icon(this, R.drawable.ic_info, this::details);
        i.setBackground(Ui.round(this, Look.card(), 14));
        info.addView(i, dp(52), dp(44));
        sizeChip = Ui.text(this, "", 15, GREY(), Gravity.CENTER);
        sizeChip.setBackground(Ui.round(this, Look.card(), 14));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(0, dp(44), 1);
        sl.leftMargin = dp(8);
        info.addView(sizeChip, sl);
        counter = Ui.text(this, "", 15, GREY(), Gravity.CENTER);
        counter.setBackground(Ui.round(this, Look.card(), 14));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, dp(44), 1);
        cl.leftMargin = dp(8);
        info.addView(counter, cl);
        page.addView(info, -1, -2);

        card = new FrameLayout(this);
        card.setPadding(dp(10), 0, dp(10), 0);
        photo = new ImageView(this);
        photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        photo.setBackground(Ui.round(this, Look.card(), 22));
        photo.setClipToOutline(true);
        card.addView(photo, -1, -1);
        play = new ImageView(this);
        play.setImageResource(R.drawable.ic_video);
        play.setColorFilter(Color.WHITE);
        play.setBackground(Ui.round(this, 0x99000000, 30));
        play.setPadding(dp(14), dp(14), dp(14), dp(14));
        card.addView(play, new FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER));
        stampDelete = stamp("ELIMINAR", RED, Gravity.TOP | Gravity.END, 14);
        stampKeep = stamp("CONSERVAR", GREEN, Gravity.TOP | Gravity.START, -14);
        card.addView(stampDelete);
        card.addView(stampKeep);
        page.addView(card, new LinearLayout.LayoutParams(-1, 0, 1));
        card.setOnTouchListener(this::drag);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER);
        buttons.setPadding(0, dp(10), 0, dp(14));
        buttons.addView(round(R.drawable.ic_trash, RED, () -> decide(DELETE, -1)), lp(64));
        buttons.addView(round(R.drawable.ic_restore, GOLD, this::undo), lp(48));
        buttons.addView(round(R.drawable.ic_check, GREEN, () -> decide(KEEP, 1)), lp(64));
        page.addView(buttons, -1, -2);

        setContentView(root);
        cur = 0;
        refresh();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        loader.shutdownNow();
    }

    private int dp(float v) { return Ui.dp(this, v); }
    private int GREY() { return Look.light ? 0xFF666666 : 0xFF9A9A9A; }

    private LinearLayout.LayoutParams lp(int size) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(dp(size), dp(size));
        l.setMargins(dp(14), 0, dp(14), 0);
        return l;
    }

    private View round(int icon, int color, Runnable run) {
        ImageView v = new ImageView(this);
        v.setImageResource(icon);
        v.setColorFilter(Color.WHITE);
        v.setPadding(dp(16), dp(16), dp(16), dp(16));
        v.setBackground(Ui.round(this, color, 40));
        v.setOnClickListener(x -> { if (!reviewing && !animating) run.run(); });
        return v;
    }

    private TextView stamp(String text, int color, int gravity, float rot) {
        TextView t = Ui.text(this, text, 26, color, Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(14), dp(6), dp(14), dp(6));
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setStroke(dp(3), color);
        g.setCornerRadius(dp(10));
        g.setColor(0x66000000);
        t.setBackground(g);
        t.setRotation(rot);
        t.setAlpha(0f);
        FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(-2, -2, gravity);
        l.setMargins(dp(26), dp(30), dp(26), 0);
        t.setLayoutParams(l);
        return t;
    }

    // ---- State ----

    private int count(int what) {
        int n = 0;
        for (int s : state) if (s == what) n++;
        return n;
    }

    private void refresh() {
        int marked = count(DELETE);
        review.setText(marked > 0 ? "Revisar (" + marked + ")" : "Revisar");
        review.setAlpha(marked > 0 ? 1f : 0.5f);
        paintStrip();
        if (cur >= files.size()) {
            photo.setImageDrawable(null);
            play.setVisibility(View.GONE);
            sizeChip.setText("");
            counter.setText(files.size() + " de " + files.size());
            if (marked > 0) showReview();
            else Util.toast(this, "Nada marcado para eliminar");
            return;
        }
        File f = files.get(cur);
        sizeChip.setText(Formatter.formatFileSize(this, f.length()));
        counter.setText((cur + 1) + " de " + files.size());
        play.setVisibility(Util.isVideo(f) ? View.VISIBLE : View.GONE);
        showPhoto(f);
    }

    private void showPhoto(File f) {
        Bitmap hit = cache.get(f.getPath());
        if (hit != null) photo.setImageBitmap(hit);
        else {
            Thumbs.load(photo, f, f.lastModified(), 400);
            final int at = cur;
            loader.execute(() -> {
                Bitmap big = Util.load(f, 1600);
                if (big == null) return;
                cache.put(f.getPath(), big);
                photo.post(() -> { if (at == cur && !reviewing) photo.setImageBitmap(big); });
            });
        }
        for (int by = 1; by <= 2; by++) {
            if (cur + by >= files.size()) break;
            File n = files.get(cur + by);
            if (cache.get(n.getPath()) != null) continue;
            loader.execute(() -> {
                Bitmap big = Util.load(n, 1600);
                if (big != null) cache.put(n.getPath(), big);
            });
        }
    }

    private void paintStrip() {
        strip.removeAllViews();
        int from = Math.max(0, cur - 2);
        for (int i = from; i < Math.min(files.size(), from + 9); i++) {
            final int idx = i;
            FrameLayout cell = new FrameLayout(this);
            ImageView im = new ImageView(this);
            im.setScaleType(ImageView.ScaleType.CENTER_CROP);
            im.setBackground(Ui.round(this, 0xFF333333, 10));
            im.setClipToOutline(true);
            Thumbs.load(im, files.get(i), files.get(i).lastModified(), 160);
            cell.addView(im, -1, -1);
            if (state[i] != PENDING) {
                im.setAlpha(0.55f);
                TextView badge = Ui.text(this, state[i] == DELETE ? "🗑" : "✓", 14, Color.WHITE, Gravity.CENTER);
                badge.setBackground(Ui.round(this, state[i] == DELETE ? 0xCC222222 : 0xCC1F7A5A, 8));
                cell.addView(badge, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP | Gravity.END));
                View line = new View(this);
                line.setBackgroundColor(state[i] == DELETE ? RED : GREEN);
                cell.addView(line, new FrameLayout.LayoutParams(-1, dp(3), Gravity.BOTTOM));
            }
            if (i == cur) {
                android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
                g.setStroke(dp(3), GOLD);
                g.setCornerRadius(dp(10));
                cell.setForeground(g);
            }
            cell.setOnClickListener(v -> { if (!reviewing && !animating) { cur = idx; refresh(); } });
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(dp(64), dp(64));
            l.rightMargin = dp(8);
            strip.addView(cell, l);
        }
    }

    // ---- Swipe ----

    private float downX;
    private VelocityTracker tracker;
    private boolean moved;

    private boolean drag(View v, MotionEvent e) {
        if (reviewing || animating || cur >= files.size()) return true;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getRawX();
                moved = false;
                tracker = VelocityTracker.obtain();
                tracker.addMovement(e);
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (tracker != null) tracker.addMovement(e);
                float dx = e.getRawX() - downX;
                if (Math.abs(dx) > dp(8)) moved = true;
                if (!moved) return true;
                photo.setTranslationX(dx);
                photo.setRotation(dx / Math.max(1, card.getWidth()) * 14f);
                float f = Math.min(1f, Math.abs(dx) / (card.getWidth() * 0.35f));
                stampDelete.setAlpha(dx < 0 ? f : 0);
                stampKeep.setAlpha(dx > 0 ? f : 0);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                float dx = e.getRawX() - downX;
                float vx = 0;
                if (tracker != null) { tracker.computeCurrentVelocity(1000); vx = tracker.getXVelocity(); tracker.recycle(); tracker = null; }
                if (!moved && e.getActionMasked() == MotionEvent.ACTION_UP) { openFull(); return true; }
                boolean far = Math.abs(dx) > card.getWidth() * 0.3f || (Math.abs(vx) > 1400 && Math.abs(dx) > dp(40));
                if (far && e.getActionMasked() == MotionEvent.ACTION_UP) decide(dx < 0 ? DELETE : KEEP, dx < 0 ? -1 : 1);
                else snapBack();
                return true;
            }
        }
        return true;
    }

    private void snapBack() {
        photo.animate().translationX(0).rotation(0).setDuration(160).start();
        stampDelete.animate().alpha(0).setDuration(120).start();
        stampKeep.animate().alpha(0).setDuration(120).start();
    }

    /** Marks the current photo and slides it away to the left (-1) or right (1). */
    private void decide(int what, int side) {
        if (cur >= files.size() || animating) return;
        animating = true;
        stampDelete.setAlpha(what == DELETE ? 1f : 0f);
        stampKeep.setAlpha(what == KEEP ? 1f : 0f);
        photo.animate().translationX(side * card.getWidth() * 1.2f).rotation(side * 18f).setDuration(190)
                .setListener(new AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(Animator a) {
                        photo.animate().setListener(null);
                        state[cur] = what;
                        history.push(cur);
                        cur++;
                        photo.setTranslationX(0);
                        photo.setRotation(0);
                        stampDelete.setAlpha(0);
                        stampKeep.setAlpha(0);
                        animating = false;
                        refresh();
                    }
                }).start();
    }

    private void undo() {
        if (history.isEmpty()) { Util.toast(this, "No hay nada que deshacer"); return; }
        int i = history.pop();
        state[i] = PENDING;
        cur = i;
        refresh();
    }

    private void openFull() {
        ViewerActivity.sequence = new ArrayList<>(files);
        startActivity(new Intent(this, ViewerActivity.class).putExtra("path", files.get(cur).getPath()));
    }

    private void details() {
        if (cur >= files.size()) return;
        File f = files.get(cur);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        String dims = o.outWidth > 0 ? o.outWidth + " × " + o.outHeight + " px\n" : "";
        new AlertDialog.Builder(this).setTitle(f.getName())
                .setMessage(dims + Formatter.formatFileSize(this, f.length()) + "\n"
                        + DateFormat.format("d MMM yyyy, HH:mm", f.lastModified()) + "\n" + f.getParent())
                .setPositiveButton("Cerrar", null).show();
    }

    // ---- Review ----

    private void showReview() {
        if (animating) return;
        List<File> marked = marked();
        if (marked.isEmpty()) { Util.toast(this, "Aún no marcaste nada para eliminar"); return; }
        reviewing = true;
        unchecked.clear();
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setBackgroundColor(Look.background());
        v.setClickable(true);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(8), dp(8), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, this::closeReview), dp(52), dp(52));
        TextView t = Ui.text(this, "REVISAR", 20, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(6), 0, 0, 0);
        top.addView(t);
        v.addView(top, -1, dp(60));
        TextView q = Ui.text(this, "", 22, Look.text(), Gravity.START);
        q.setPadding(dp(20), dp(12), dp(20), dp(6));
        v.addView(q);
        TextView trash = Ui.text(this, "No, quiero que vaya a la papelera", 17, TEAL, Gravity.START);
        trash.setPadding(dp(20), dp(6), dp(20), dp(14));
        v.addView(trash);

        GridView grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(dp(4));
        grid.setVerticalSpacing(dp(4));
        grid.setPadding(dp(4), 0, dp(4), 0);
        grid.setSelector(android.R.color.transparent);
        BaseAdapter ad = new BaseAdapter() {
            public int getCount() { return marked.size(); }
            public Object getItem(int i) { return marked.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup parent) {
                FrameLayout cell = new FrameLayout(SwipeCleanActivity.this);
                int side = (parent.getWidth() - dp(16)) / 3;
                cell.setLayoutParams(new AbsListView.LayoutParams(side, side));
                ImageView im = new ImageView(SwipeCleanActivity.this);
                im.setScaleType(ImageView.ScaleType.CENTER_CROP);
                File f = marked.get(i);
                Thumbs.load(im, f, f.lastModified(), 300);
                cell.addView(im, -1, -1);
                boolean on = !unchecked.contains(f);
                im.setAlpha(on ? 1f : 0.45f);
                TextView c = Ui.text(SwipeCleanActivity.this, on ? "✓" : "", 18, Color.WHITE, Gravity.CENTER);
                c.setBackground(Ui.round(SwipeCleanActivity.this, on ? 0xFF1F7A5A : 0x88000000, 8));
                FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(dp(30), dp(30), Gravity.TOP | Gravity.START);
                l.setMargins(dp(6), dp(6), 0, 0);
                cell.addView(c, l);
                return cell;
            }
        };
        grid.setAdapter(ad);
        v.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView go = Ui.text(this, "", 17, Color.WHITE, Gravity.CENTER);
        go.setTypeface(Typeface.DEFAULT_BOLD);
        go.setBackground(Ui.round(this, RED, 30));
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-1, dp(56));
        gl.setMargins(dp(20), dp(10), dp(20), dp(16));
        v.addView(go, gl);

        Runnable text = () -> {
            int n = marked.size() - unchecked.size();
            q.setText(n == 1 ? "¿Eliminar 1 archivo permanentemente?" : "¿Eliminar " + n + " archivos permanentemente?");
            go.setText(n == 0 ? "Nada que eliminar" : "Eliminar " + n);
            go.setAlpha(n == 0 ? 0.4f : 1f);
            trash.setAlpha(n == 0 ? 0.4f : 1f);
        };
        text.run();
        grid.setOnItemClickListener((p, view, i, id) -> {
            File f = marked.get(i);
            if (!unchecked.remove(f)) unchecked.add(f);
            ad.notifyDataSetChanged();
            text.run();
        });
        go.setOnClickListener(x -> finishWith(marked, true));
        trash.setOnClickListener(x -> finishWith(marked, false));
        reviewView = v;
        root.addView(v, -1, -1);
    }

    private List<File> marked() {
        List<File> out = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) if (state[i] == DELETE) out.add(files.get(i));
        return out;
    }

    private void closeReview() {
        if (reviewView != null) root.removeView(reviewView);
        reviewView = null;
        reviewing = false;
        if (cur >= files.size()) { cur = files.size() - 1; refresh(); }
    }

    private void finishWith(List<File> marked, boolean forever) {
        List<File> go = new ArrayList<>();
        for (File f : marked) if (!unchecked.contains(f)) go.add(f);
        if (go.isEmpty()) { Util.toast(this, "No hay nada seleccionado"); return; }
        int failed = 0;
        if (forever) {
            Store.setFavorite(go, false);
            for (File f : go) if (!f.delete() && f.exists()) failed++;
            Util.scan(this, go.toArray(new File[0]));
        } else failed = Store.trash(this, go);
        int ok = go.size() - failed;
        Util.toast(this, (forever ? "Eliminados: " : "Enviados a la papelera: ") + ok + (failed > 0 ? " (fallaron " + failed + ")" : ""));
        finish();
    }

    private void back() {
        if (reviewing) { closeReview(); return; }
        if (count(DELETE) > 0 || count(KEEP) > 0)
            Util.confirm(this, "¿Salir? Se perderán las marcas que hiciste (no se eliminó nada).", this::finish);
        else finish();
    }

    @Override public void onBackPressed() { back(); }
}
