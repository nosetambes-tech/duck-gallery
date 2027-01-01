package com.duck.gallery;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.text.format.Formatter;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.*;

import java.io.File;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Sorts the photos of one album into two other albums: swipe left for the left album, right for the
 * right one, double tap to leave the photo where it is. Files are moved when the screen is closed.
 */
public class SortActivity extends Activity {
    private static final int PENDING = 0, LEFT = 1, RIGHT = 2, STAY = 3;
    private static final int BLUE = 0xFF3B82F6, GREEN = 0xFF2FB36B, GOLD = 0xFFF2B01E, GRAYC = 0xFF7A8088, TEAL = 0xFF2BB3A3;

    /** Photos chosen from the gallery ("Ordenar desde aquí"): they can come from several folders. */
    static List<File> custom;

    static void startWith(Activity a, List<File> list) {
        custom = new ArrayList<>(list);
        a.startActivity(new Intent(a, SortActivity.class).putExtra("list", true));
    }

    private boolean fromList;
    private File src, left, right;
    private List<File> files = new ArrayList<>();
    private int[] state;
    private int cur;
    private final ArrayDeque<Integer> history = new ArrayDeque<>();
    private final ExecutorService loader = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> cache = new LruCache<>(5);

    private FrameLayout root, card;
    private LinearLayout page, strip;
    private ZoomImageView photo;
    private TextView stampLeft, stampRight, stampStay, sizeChip, counter;
    private View tintBg, doneView;
    private ProgressBar progress;
    private boolean sorting, animating, viewing, flushed;

    private int dp(float v) { return Ui.dp(this, v); }
    private int grey() { return Look.light ? 0xFF666666 : 0xFF9A9A9A; }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(Look.background());
        setContentView(root);
        String s = getIntent().getStringExtra("src");
        if (s != null) src = new File(s);
        fromList = getIntent().getBooleanExtra("list", false) && custom != null;
        setup();
    }

    @Override protected void onResume() {
        super.onResume();
        viewing = false;
    }

    /** Moves what was chosen once the person leaves the screen (not while just looking at a photo). */
    @Override protected void onStop() {
        super.onStop();
        if (!viewing) flush();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        loader.shutdownNow();
    }

    private void flush() {
        final List<File[]> go = new ArrayList<>();
        for (int i = 0; sorting && i < files.size(); i++) {
            if (state[i] == LEFT) go.add(new File[]{files.get(i), left});
            else if (state[i] == RIGHT) go.add(new File[]{files.get(i), right});
        }
        if (go.isEmpty()) return;
        // what is moved is marked as done so it is not moved twice
        for (int i = 0; i < files.size(); i++) if (state[i] == LEFT || state[i] == RIGHT) state[i] = STAY;
        history.clear();
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            List<File> touched = new ArrayList<>();
            for (File[] p : go) {
                try {
                    if (!p[1].exists()) p[1].mkdirs();
                    File t = Util.unique(p[1], p[0].getName());
                    if (Util.rename(p[0], t)) { touched.add(t); touched.add(p[0]); }
                } catch (Exception ignored) { }
            }
            if (!touched.isEmpty()) Util.scan(app, touched.toArray(new File[0]));
            Library.stale = true;
        }).start();
    }

    // ------------------------------------------------------------------ choose albums

    private View topBar(String title, Runnable back, String rightText, Runnable right) {
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(4), dp(8), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, back), dp(48), dp(48));
        TextView t = Ui.text(this, title, 18, Look.text(), Gravity.START);
        t.setTypeface(Look.bold());
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding(dp(6), 0, dp(6), 0);
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        if (rightText != null) {
            TextView r = Ui.text(this, rightText, 16, TEAL, Gravity.CENTER);
            r.setTypeface(Look.bold());
            r.setPadding(dp(12), dp(8), dp(12), dp(8));
            r.setOnClickListener(v -> right.run());
            top.addView(r);
        }
        return top;
    }

    private void setup() {
        sorting = false;
        root.removeAllViews();
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        root.addView(c, -1, -1);
        c.addView(topBar("Ordenar en dos álbumes", this::finish, null, null), -1, dp(52));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(10), dp(16), dp(10));
        TextView t = Ui.text(this, "Elige de qué álbum salen las fotos y a qué dos álbumes las vas a mandar. Desliza a la izquierda o a la derecha para mover; desliza hacia abajo para dejarla donde está; doble toque la guarda en favoritos ♥.", 14, grey(), Gravity.START);
        t.setPadding(0, 0, 0, dp(14));
        body.addView(t);
        if (fromList) {
            TextView o = Ui.text(this, "Origen: las " + custom.size() + " fotos desde la que elegiste, hacia abajo", 15, Look.text(), Gravity.START);
            o.setTypeface(Look.bold());
            o.setPadding(0, 0, 0, dp(12));
            body.addView(o);
        } else body.addView(slot("Origen · de aquí salen las fotos", src, f -> src = f));
        body.addView(slot("← Izquierda", left, f -> left = f));
        body.addView(slot("Derecha →", right, f -> right = f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(18);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        body.addView(Ui.pill(this, "Empezar", this::begin), lp);
        c.addView(body, -1, -2);
    }

    private interface Setter { void set(File f); }

    /** First photo of an album, used as its cover. */
    private File cover(File dir) {
        if (dir == null) return null;
        for (File f : Util.media(dir)) if (!PhotoLock.is(f)) return f;
        return null;
    }

    private View slot(String label, File cur, Setter set) {
        LinearLayout row = Ui.press(new LinearLayout(this));
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Ui.round(this, Look.card(), 18));
        row.setPadding(dp(10), dp(10), dp(14), dp(10));
        ImageView im = new ImageView(this);
        im.setScaleType(ImageView.ScaleType.CENTER_CROP);
        im.setBackground(Ui.round(this, 0xFF333333, 14));
        im.setClipToOutline(true);
        File cv = cover(cur);
        if (cv != null) Thumbs.load(im, cv, cv.lastModified(), 300);
        else { im.setScaleType(ImageView.ScaleType.CENTER_INSIDE); im.setImageResource(R.drawable.ic_albums); im.setColorFilter(0xFF888888); im.setPadding(dp(16), dp(16), dp(16), dp(16)); }
        row.addView(im, dp(64), dp(64));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), 0, 0, 0);
        col.addView(Ui.text(this, label, 12, grey(), Gravity.START));
        TextView v = Ui.text(this, cur == null ? "Toca para elegir" : cur.getName(), 17, cur == null ? grey() : Look.text(), Gravity.START);
        v.setTypeface(Look.bold());
        v.setSingleLine();
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(v);
        if (cur != null) col.addView(Ui.text(this, Util.media(cur).size() + " archivos", 12, grey(), Gravity.START));
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        row.setOnClickListener(x -> MovePicker.pick(this, label.replace("← ", "").replace(" →", "").replace(" · de aquí salen las fotos", ""), d -> { set.set(d); setup(); }));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(10);
        row.setLayoutParams(lp);
        return row;
    }

    private void begin() {
        if ((!fromList && src == null) || left == null || right == null) { Util.toast(this, fromList ? "Elige los dos álbumes" : "Elige los tres álbumes"); return; }
        if (left.equals(right)) { Util.toast(this, "Izquierda y derecha deben ser distintos"); return; }
        if (!fromList && (src.equals(left) || src.equals(right))) { Util.toast(this, "El origen debe ser distinto de los destinos"); return; }
        files = new ArrayList<>();
        if (fromList) { for (File f : custom) if (f.isFile() && !PhotoLock.is(f)) files.add(f); }
        else for (File f : Util.media(src)) if (!PhotoLock.is(f)) files.add(f);
        if (files.isEmpty()) { Util.toast(this, "El álbum de origen no tiene fotos ni videos"); return; }
        state = new int[files.size()];
        history.clear();
        cache.evictAll();
        cur = 0;
        sorting = true;
        build();
    }

    // ------------------------------------------------------------------ sorting screen (same look as cleaning)

    private void build() {
        root.removeAllViews();
        doneView = null;
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        root.addView(page, -1, -1);
        page.addView(topBar(fromList ? "Desde aquí" : src.getName(), this::back, "Terminar", this::finishNow), -1, dp(52));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(Math.max(1, files.size()));
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
        progress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Look.card()));
        LinearLayout.LayoutParams pgl = new LinearLayout.LayoutParams(-1, dp(4));
        pgl.setMargins(dp(16), 0, dp(16), dp(4));
        page.addView(progress, pgl);

        strip = new LinearLayout(this);
        strip.setPadding(dp(10), dp(4), 0, dp(4));
        page.addView(strip, new LinearLayout.LayoutParams(-1, dp(54)));

        LinearLayout info = new LinearLayout(this);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setPadding(dp(10), dp(2), dp(10), dp(6));
        sizeChip = Ui.text(this, "", 13, grey(), Gravity.CENTER);
        sizeChip.setBackground(Ui.round(this, Look.card(), 14));
        info.addView(sizeChip, new LinearLayout.LayoutParams(0, dp(32), 1));
        counter = Ui.text(this, "", 13, grey(), Gravity.CENTER);
        counter.setBackground(Ui.round(this, Look.card(), 14));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, dp(32), 1);
        cl.leftMargin = dp(6);
        info.addView(counter, cl);
        page.addView(info, -1, -2);

        card = new FrameLayout(this);
        card.setPadding(dp(6), 0, dp(6), 0);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        tintBg = new View(this);
        tintBg.setAlpha(0f);
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(-1, -1);
        tl.setMargins(dp(6), dp(2), dp(6), dp(2));
        card.addView(tintBg, tl);
        photo = new ZoomImageView(this, null);
        photo.pager = this::drag;
        photo.doubleTap = () -> {
            if (animating || cur >= files.size() || doneView != null) return;
            Hearts.toggle(this, card, files.get(cur));
            paintStrip();
        };
        photo.tap = () -> { if (!animating && cur < files.size()) openFull(); };
        photo.setBackground(Ui.round(this, Look.card(), 28));
        photo.setElevation(dp(6));
        photo.setClipToOutline(true);
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(-1, -1);
        pl.setMargins(0, dp(2), 0, dp(2));
        card.addView(photo, pl);
        stampLeft = stamp("←  " + left.getName(), BLUE, Gravity.TOP | Gravity.END, 14);
        stampRight = stamp(right.getName() + "  →", GREEN, Gravity.TOP | Gravity.START, -14);
        stampStay = stamp("Se queda aquí", GRAYC, Gravity.CENTER, 0);
        card.addView(stampLeft);
        card.addView(stampRight);
        card.addView(stampStay);
        page.addView(card, new LinearLayout.LayoutParams(-1, 0, 1));

        // destination albums with their covers
        LinearLayout dest = new LinearLayout(this);
        dest.setGravity(Gravity.CENTER_VERTICAL);
        dest.setPadding(dp(14), dp(6), dp(14), 0);
        dest.addView(destChip(left, "←", true), new LinearLayout.LayoutParams(0, -2, 1));
        TextView mid = Ui.text(this, "abajo: se queda · doble toque: ♥", 11, grey(), Gravity.CENTER);
        mid.setPadding(dp(6), 0, dp(6), 0);
        dest.addView(mid, new LinearLayout.LayoutParams(0, -2, 0.8f));
        dest.addView(destChip(right, "→", false), new LinearLayout.LayoutParams(0, -2, 1));
        page.addView(dest, -1, -2);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER);
        buttons.setPadding(dp(6), dp(5), dp(6), dp(5));
        buttons.setBackground(Ui.round(this, Look.bar(), 30));
        buttons.addView(pillText("←", BLUE, () -> decide(LEFT, -1)), pillLp());
        buttons.addView(pillText("Quedarse", GRAYC, () -> decide(STAY, 2)), pillLp());
        buttons.addView(pillIcon(R.drawable.ic_restore, GOLD, this::undo), pillLp());
        buttons.addView(pillText("→", GREEN, () -> decide(RIGHT, 1)), pillLp());
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-2, -2);
        bl.gravity = Gravity.CENTER_HORIZONTAL;
        bl.setMargins(0, dp(6), 0, dp(12));
        page.addView(buttons, bl);
        root.post(() -> { if (!isDestroyed() && doneView == null && sorting) refresh(); });
    }

    private View destChip(File dir, String arrow, boolean leftSide) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL | (leftSide ? Gravity.START : Gravity.END));
        ImageView im = new ImageView(this);
        im.setScaleType(ImageView.ScaleType.CENTER_CROP);
        im.setBackground(Ui.round(this, 0xFF333333, 10));
        im.setClipToOutline(true);
        File cv = cover(dir);
        if (cv != null) Thumbs.load(im, cv, cv.lastModified(), 160);
        TextView a = Ui.text(this, arrow, 18, leftSide ? BLUE : GREEN, Gravity.CENTER);
        a.setTypeface(Look.bold());
        TextView n = Ui.text(this, dir.getName(), 12, Look.text(), leftSide ? Gravity.START : Gravity.END);
        n.setSingleLine();
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        n.setPadding(dp(6), 0, dp(6), 0);
        if (leftSide) { r.addView(a); r.addView(im, dp(34), dp(34)); r.addView(n, new LinearLayout.LayoutParams(0, -2, 1)); }
        else { r.addView(n, new LinearLayout.LayoutParams(0, -2, 1)); r.addView(im, dp(34), dp(34)); r.addView(a); }
        return r;
    }

    private LinearLayout.LayoutParams pillLp() {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(dp(74), dp(46));
        l.setMargins(dp(3), 0, dp(3), 0);
        return l;
    }

    private View pillText(String text, int color, Runnable run) {
        TextView v = Ui.text(this, text, text.length() == 1 ? 22 : 12, Color.WHITE, Gravity.CENTER);
        v.setTypeface(Look.bold());
        v.setSingleLine();
        v.setBackground(Ui.round(this, color, 21));
        v.setOnClickListener(x -> { if (!animating && doneView == null) run.run(); });
        return v;
    }

    private View pillIcon(int icon, int color, Runnable run) {
        ImageView v = new ImageView(this);
        v.setImageResource(icon);
        v.setColorFilter(Color.WHITE);
        v.setPadding(dp(23), dp(10), dp(23), dp(10));
        v.setBackground(Ui.round(this, color, 21));
        v.setOnClickListener(x -> { if (!animating) run.run(); });
        return v;
    }

    private TextView stamp(String text, int color, int gravity, float rot) {
        TextView t = Ui.text(this, text, 17, Color.WHITE, Gravity.CENTER);
        t.setTypeface(Look.bold());
        t.setSingleLine();
        t.setMaxWidth(dp(230));
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding(dp(18), dp(8), dp(18), dp(8));
        t.setBackground(Ui.round(this, color, 22));
        t.setElevation(dp(8));
        t.setRotation(rot);
        t.setAlpha(0f);
        FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(-2, -2, gravity);
        l.setMargins(dp(26), dp(30), dp(26), gravity == Gravity.CENTER ? dp(30) : 0);
        t.setLayoutParams(l);
        return t;
    }

    private int count(int what) {
        int n = 0;
        for (int s : state) if (s == what) n++;
        return n;
    }

    private void refresh() {
        paintStrip();
        progress.setProgress(Math.min(cur, files.size()));
        if (cur >= files.size()) {
            photo.setImageDrawable(null);
            sizeChip.setText("");
            counter.setText(files.size() + " de " + files.size());
            showDone();
            return;
        }
        File f = files.get(cur);
        sizeChip.setText(Formatter.formatFileSize(this, f.length()));
        counter.setText((cur + 1) + " de " + files.size());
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
                photo.post(() -> { if (at == cur && doneView == null) { photo.setTag(null); photo.setImageBitmap(big); } });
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
        final Set<String> favs = Store.favorites();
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
                int col = state[i] == LEFT ? BLUE : state[i] == RIGHT ? GREEN : GRAYC;
                im.setAlpha(0.55f);
                TextView badge = Ui.text(this, state[i] == LEFT ? "←" : state[i] == RIGHT ? "→" : "•", 11, Color.WHITE, Gravity.CENTER);
                badge.setBackground(Ui.round(this, col, 8));
                cell.addView(badge, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP | Gravity.END));
                View line = new View(this);
                line.setBackgroundColor(col);
                cell.addView(line, new FrameLayout.LayoutParams(-1, dp(3), Gravity.BOTTOM));
            }
            if (favs.contains(files.get(i).getPath())) {
                TextView heart = Ui.text(this, "♥", 12, 0xFFFF4D6D, Gravity.CENTER);
                heart.setShadowLayer(4, 0, 1, Color.BLACK);
                cell.addView(heart, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP | Gravity.START));
            }
            if (i == cur) {
                android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
                g.setStroke(dp(3), GOLD);
                g.setCornerRadius(dp(10));
                cell.setForeground(g);
            }
            cell.setOnClickListener(v -> { if (!animating && doneView == null) { cur = idx; refresh(); } });
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(dp(46), dp(46));
            l.rightMargin = dp(6);
            strip.addView(cell, l);
        }
    }

    // ---- Swipe (same feel as cleaning; sensitivity comes from Ajustes) ----

    private float downX, downY;
    private VelocityTracker tracker;
    private boolean moved, vertical;

    private boolean drag(View v, MotionEvent e) {
        if (animating || doneView != null || cur >= files.size()) return true;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getRawX();
                downY = e.getRawY();
                moved = false;
                vertical = false;
                if (tracker != null) tracker.recycle();
                tracker = VelocityTracker.obtain();
                tracker.addMovement(e);
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (tracker == null) return true;
                tracker.addMovement(e);
                float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                if (!moved && (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6))) {
                    moved = true;
                    vertical = Math.abs(dy) > Math.abs(dx);
                }
                if (!moved) return true;
                if (vertical) {
                    float d = Math.max(0, dy) * 1.3f * Look.sens;
                    photo.setTranslationY(d);
                    float k = Math.min(1f, d / (card.getHeight() * 0.2f));
                    photo.setScaleX(1f - 0.08f * k);
                    photo.setScaleY(1f - 0.08f * k);
                    tintBg.setBackground(Ui.round(this, GRAYC, 28));
                    tintBg.setAlpha(k * 0.9f);
                    stampStay.setAlpha(k);
                    return true;
                }
                dx *= 1.3f * Look.sens;
                photo.setTranslationX(dx);
                photo.setRotation(dx / Math.max(1, card.getWidth()) * 16f);
                float f = Math.min(1f, Math.abs(dx) / (card.getWidth() * 0.2f));
                tintBg.setBackground(Ui.round(this, dx < 0 ? BLUE : GREEN, 28));
                tintBg.setAlpha(f * 0.9f);
                stampLeft.setAlpha(dx < 0 ? f : 0);
                stampRight.setAlpha(dx > 0 ? f : 0);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (tracker == null) return true;
                float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                tracker.computeCurrentVelocity(1000);
                float vx = tracker.getXVelocity(), vy = tracker.getYVelocity();
                tracker.recycle();
                tracker = null;
                if (!moved) return true;
                boolean up = e.getActionMasked() == MotionEvent.ACTION_UP;
                if (vertical) {
                    dy *= 1.3f * Look.sens;
                    boolean far = dy > card.getHeight() * 0.14f || (vy > 500 / Look.sens && dy > dp(14) / Look.sens);
                    if (far && up) decide(STAY, 2);
                    else snapBack();
                    return true;
                }
                dx *= 1.3f * Look.sens;
                boolean far = Math.abs(dx) > card.getWidth() * 0.14f || (Math.abs(vx) > 500 / Look.sens && Math.abs(dx) > dp(14) / Look.sens);
                if (far && up) decide(dx < 0 ? LEFT : RIGHT, dx < 0 ? -1 : 1);
                else snapBack();
                return true;
            }
        }
        return true;
    }

    private void snapBack() {
        photo.animate().translationX(0).translationY(0).rotation(0).scaleX(1f).scaleY(1f).setDuration(160).start();
        stampStay.animate().alpha(0).setDuration(120).start();
        tintBg.animate().alpha(0).setDuration(140).start();
        stampLeft.animate().alpha(0).setDuration(120).start();
        stampRight.animate().alpha(0).setDuration(120).start();
    }

    /** side: -1 slides left, 1 slides right, 0 stays in place (fades). */
    private void decide(int what, int side) {
        if (cur >= files.size() || animating) return;
        animating = true;
        stampLeft.setAlpha(what == LEFT ? 1f : 0f);
        stampRight.setAlpha(what == RIGHT ? 1f : 0f);
        stampStay.setAlpha(what == STAY ? 1f : 0f);
        tintBg.setBackground(Ui.round(this, what == LEFT ? BLUE : what == RIGHT ? GREEN : GRAYC, 28));
        tintBg.setAlpha(0.9f);
        android.view.ViewPropertyAnimator an = photo.animate();
        if (side == 0) an.scaleX(0.9f).scaleY(0.9f).alpha(0f);
        else if (side == 2) an.translationY(card.getHeight() * 1.1f).alpha(0f);
        else an.translationX(side * card.getWidth() * 1.2f).rotation(side * 18f);
        an.setDuration(side == 0 ? 220 : 190).setListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) {
                photo.animate().setListener(null);
                state[cur] = what;
                history.push(cur);
                cur++;
                photo.setTranslationX(0);
                photo.setTranslationY(0);
                photo.setRotation(0);
                photo.setScaleX(1f);
                photo.setScaleY(1f);
                photo.setAlpha(1f);
                stampLeft.setAlpha(0);
                stampRight.setAlpha(0);
                stampStay.setAlpha(0);
                tintBg.setAlpha(0);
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
        closeDone();
        refresh();
    }

    private void openFull() {
        viewing = true;
        ViewerActivity.sequence = new ArrayList<>(files);
        startActivity(new Intent(this, ViewerActivity.class).putExtra("path", files.get(cur).getPath()));
    }

    // ---- Done ----

    private void closeDone() {
        if (doneView != null) root.removeView(doneView);
        doneView = null;
    }

    private void showDone() {
        if (doneView != null) return;
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER);
        v.setBackgroundColor(Look.background());
        v.setClickable(true);
        ImageView ok = new ImageView(this);
        ok.setImageResource(R.drawable.ic_check);
        ok.setColorFilter(Color.WHITE);
        ok.setPadding(dp(26), dp(26), dp(26), dp(26));
        ok.setBackground(Ui.round(this, GREEN, 60));
        v.addView(ok, dp(96), dp(96));
        TextView t = Ui.text(this, "¡Listo!", 26, Look.text(), Gravity.CENTER);
        t.setTypeface(Look.bold());
        t.setPadding(0, dp(18), 0, dp(6));
        v.addView(t);
        TextView s = Ui.text(this, count(LEFT) + " irán a " + left.getName() + "\n" + count(RIGHT) + " irán a " + right.getName() + "\n" + count(STAY) + " se quedan donde están", 15, grey(), Gravity.CENTER);
        v.addView(s);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(26);
        v.addView(Ui.pill(this, "Mover y terminar", this::finishNow), lp);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(-2, -2);
        lp2.topMargin = dp(10);
        v.addView(Ui.pill(this, "Deshacer la última", this::undo), lp2);
        doneView = v;
        root.addView(v, -1, -1);
    }

    private void finishNow() {
        int n = count(LEFT) + count(RIGHT);
        flush();
        if (n > 0) Util.toast(this, "Moviendo " + n + (n == 1 ? " archivo…" : " archivos…"));
        finish();
    }

    private void back() {
        if (!sorting) { finish(); return; }
        int n = count(LEFT) + count(RIGHT);
        if (n > 0) Util.confirm(this, "¿Salir? Se moverán las " + n + " fotos que ya elegiste.", this::finishNow);
        else finish();
    }

    @Override public void onBackPressed() { back(); }
}
