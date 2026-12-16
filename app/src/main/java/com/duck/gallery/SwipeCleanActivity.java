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
    private ZoomImageView photo;
    private ImageView play;
    private TextView stampDelete, stampKeep, title, sizeChip, review, counter;
    private LinearLayout strip;
    private View reviewView;
    private boolean reviewing, animating;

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
        top.setPadding(dp(8), dp(4), dp(8), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, this::back), dp(48), dp(48));
        title = Ui.text(this, dir.getName(), 18, Look.text(), Gravity.START);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setMaxLines(1);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setPadding(dp(6), 0, dp(6), 0);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        review = Ui.text(this, "Revisar", 16, TEAL, Gravity.CENTER);
        review.setTypeface(Typeface.DEFAULT_BOLD);
        review.setPadding(dp(12), dp(8), dp(12), dp(8));
        review.setOnClickListener(v -> showReview());
        top.addView(review);
        page.addView(top, -1, dp(52));

        strip = new LinearLayout(this);
        strip.setPadding(dp(10), dp(4), 0, dp(4));
        page.addView(strip, new LinearLayout.LayoutParams(-1, dp(54)));

        LinearLayout info = new LinearLayout(this);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setPadding(dp(10), dp(2), dp(10), dp(6));
        ImageView i = Ui.icon(this, R.drawable.ic_info, this::details);
        i.setBackground(Ui.round(this, Look.card(), 14));
        info.addView(i, dp(40), dp(32));
        sizeChip = Ui.text(this, "", 13, GREY(), Gravity.CENTER);
        sizeChip.setBackground(Ui.round(this, Look.card(), 14));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(0, dp(32), 1);
        sl.leftMargin = dp(6);
        info.addView(sizeChip, sl);
        counter = Ui.text(this, "", 13, GREY(), Gravity.CENTER);
        counter.setBackground(Ui.round(this, Look.card(), 14));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, dp(32), 1);
        cl.leftMargin = dp(6);
        info.addView(counter, cl);
        page.addView(info, -1, -2);

        card = new FrameLayout(this);
        card.setPadding(dp(6), 0, dp(6), 0);
        photo = new ZoomImageView(this, null);
        photo.pager = this::drag;
        photo.tap = () -> { if (!reviewing && !animating && cur < files.size()) openFull(); };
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

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER);
        buttons.setPadding(0, dp(8), 0, dp(10));
        buttons.addView(pillButton(R.drawable.ic_trash, RED, () -> decide(DELETE, -1)), pillLp());
        buttons.addView(pillButton(R.drawable.ic_restore, GOLD, this::undo), pillLp());
        buttons.addView(pillButton(R.drawable.ic_check, GREEN, () -> decide(KEEP, 1)), pillLp());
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

    private LinearLayout.LayoutParams pillLp() {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(dp(84), dp(42));
        l.setMargins(dp(8), 0, dp(8), 0);
        return l;
    }

    private View pillButton(int icon, int color, Runnable run) {
        ImageView v = new ImageView(this);
        v.setImageResource(icon);
        v.setColorFilter(Color.WHITE);
        v.setPadding(dp(27), dp(10), dp(27), dp(10));
        v.setBackground(Ui.round(this, color, 21));
        v.setOnClickListener(x -> { if (!reviewing && !animating) run.run(); });
        return v;
    }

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
                TextView badge = Ui.text(this, state[i] == DELETE ? "🗑" : "✓", 10, Color.WHITE, Gravity.CENTER);
                badge.setBackground(Ui.round(this, state[i] == DELETE ? 0xCC222222 : 0xCC1F7A5A, 8));
                cell.addView(badge, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP | Gravity.END));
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
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(dp(46), dp(46));
            l.rightMargin = dp(6);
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
                if (tracker == null) return true;
                tracker.addMovement(e);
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
                if (tracker == null) return true;
                float dx = e.getRawX() - downX;
                tracker.computeCurrentVelocity(1000);
                float vx = tracker.getXVelocity();
                tracker.recycle();
                tracker = null;
                if (!moved) return true;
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

    private TextView pill(String text, int fill, int ink, boolean outline) {
        TextView t = Ui.text(this, text, 16, ink, Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setCornerRadius(dp(28));
        if (outline) g.setStroke(dp(2), fill); else g.setColor(fill);
        t.setBackground(g);
        return t;
    }

    private void showReview() {
        if (animating) return;
        final List<File> marked = marked();
        if (marked.isEmpty()) { Util.toast(this, "Aún no marcaste nada para eliminar"); return; }
        reviewing = true;
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setBackgroundColor(Look.background());
        v.setClickable(true);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(8), dp(16), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, this::closeReview), dp(52), dp(52));
        TextView t = Ui.text(this, "Revisar", 24, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(6), 0, 0, 0);
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        TextView keepGoing = Ui.text(this, "Seguir revisando", 15, TEAL, Gravity.CENTER);
        keepGoing.setTypeface(Typeface.DEFAULT_BOLD);
        keepGoing.setOnClickListener(x -> closeReview());
        top.addView(keepGoing);
        v.addView(top, -1, dp(60));

        LinearLayout summary = new LinearLayout(this);
        summary.setOrientation(LinearLayout.VERTICAL);
        summary.setPadding(dp(20), dp(16), dp(20), dp(16));
        summary.setBackground(Ui.round(this, Look.card(), 26));
        TextView q = Ui.text(this, "", 21, Look.text(), Gravity.START);
        q.setTypeface(Typeface.DEFAULT_BOLD);
        summary.addView(q);
        TextView sub = Ui.text(this, "", 14, GREY(), Gravity.START);
        sub.setPadding(0, dp(4), 0, 0);
        summary.addView(sub);
        TextView hint = Ui.text(this, "Toca la ✕ de una foto para sacarla de la lista: se conserva.", 13, GREY(), Gravity.START);
        hint.setPadding(0, dp(10), 0, 0);
        summary.addView(hint);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.setMargins(dp(14), dp(10), dp(14), dp(10));
        v.addView(summary, sl);

        GridView grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(dp(8));
        grid.setVerticalSpacing(dp(8));
        grid.setPadding(dp(14), dp(4), dp(14), dp(110));
        grid.setClipToPadding(false);
        grid.setSelector(android.R.color.transparent);
        BaseAdapter ad = new BaseAdapter() {
            public int getCount() { return marked.size(); }
            public Object getItem(int i) { return marked.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup parent) {
                FrameLayout cell = new FrameLayout(SwipeCleanActivity.this);
                int side = (parent.getWidth() - dp(44)) / 3;
                cell.setLayoutParams(new AbsListView.LayoutParams(side, side));
                ImageView im = new ImageView(SwipeCleanActivity.this);
                im.setScaleType(ImageView.ScaleType.CENTER_CROP);
                im.setBackground(Ui.round(SwipeCleanActivity.this, 0xFF333333, 18));
                im.setClipToOutline(true);
                File f = marked.get(i);
                Thumbs.load(im, f, f.lastModified(), 300);
                cell.addView(im, -1, -1);
                if (Util.isVideo(f)) {
                    TextView play = Ui.text(SwipeCleanActivity.this, "▶", 12, Color.WHITE, Gravity.CENTER);
                    play.setBackground(Ui.round(SwipeCleanActivity.this, 0x99000000, 10));
                    FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.BOTTOM | Gravity.START);
                    pl.setMargins(dp(6), 0, 0, dp(6));
                    cell.addView(play, pl);
                }
                TextView x = Ui.text(SwipeCleanActivity.this, "✕", 15, Color.WHITE, Gravity.CENTER);
                x.setBackground(Ui.round(SwipeCleanActivity.this, 0xCC000000, 16));
                FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP | Gravity.END);
                l.setMargins(0, dp(6), dp(6), 0);
                x.setOnClickListener(w -> {
                    int idx = files.indexOf(f);
                    if (idx >= 0) state[idx] = KEEP;
                    marked.remove(f);
                    refreshBar.run();
                    notifyDataSetChanged();
                    paintStrip();
                    review.setText(count(DELETE) > 0 ? "Revisar (" + count(DELETE) + ")" : "Revisar");
                    if (marked.isEmpty()) {
                        Util.toast(SwipeCleanActivity.this, "Ya no queda nada en la lista");
                        closeReview();
                    }
                });
                cell.addView(x, l);
                return cell;
            }
        };
        grid.setAdapter(ad);
        grid.setOnItemClickListener((p2, view, i, id) -> {
            ViewerActivity.sequence = new ArrayList<>(marked);
            startActivity(new Intent(this, ViewerActivity.class).putExtra("path", marked.get(i).getPath()));
        });
        v.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(dp(14), dp(12), dp(14), dp(16));
        actions.setBackgroundColor(Look.background());
        TextView toTrash = pill("A la papelera", TEAL, TEAL, true);
        TextView go = pill("", RED, Color.WHITE, false);
        LinearLayout.LayoutParams a1 = new LinearLayout.LayoutParams(0, dp(54), 1);
        a1.rightMargin = dp(10);
        actions.addView(toTrash, a1);
        actions.addView(go, new LinearLayout.LayoutParams(0, dp(54), 1));
        v.addView(actions, -1, -2);

        refreshBar = () -> {
            int n = marked.size();
            long bytes = 0;
            for (File f : marked) bytes += f.length();
            q.setText(n == 1 ? "¿Eliminar 1 archivo para siempre?" : "¿Eliminar " + n + " archivos para siempre?");
            sub.setText(Formatter.formatFileSize(this, bytes) + " se liberarán");
            go.setText("Eliminar " + n);
        };
        refreshBar.run();
        go.setOnClickListener(x -> finishWith(marked, true));
        toTrash.setOnClickListener(x -> finishWith(marked, false));
        reviewView = v;
        root.addView(v, -1, -1);
    }

    private Runnable refreshBar = () -> { };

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
        go.addAll(marked);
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
