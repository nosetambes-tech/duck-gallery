package com.duck.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

/**
 * Photo editor. Geometry (rotate, flip, crop) is kept as a list of steps and color as a few numbers,
 * so undo is instant and the final picture is made from the full-size original when saving.
 */
public class EditorActivity extends Activity {
    private static final int CROP = 0, ADJUST = 1, FILTER = 2, ROTATE = 3;
    private static final String[] TOOLS = {"Recortar", "Ajustar", "Filtros", "Girar"};
    private static final String[] FILTERS = {"Original", "B/N", "Sepia", "Frío", "Cálido", "Vintage", "Intenso", "Suave", "Boceto", "Tinta", "Dibujo"};
    private static final String[] ADJUSTS = {"Brillo", "Contraste", "Saturación", "Calidez"};
    private static final String[] SHAPES = {"Libre", "Original", "1:1", "4:3", "3:4", "16:9", "9:16"};
    private static final float[] SHAPE_RATIO = {0, -1, 1, 4 / 3f, 3 / 4f, 16 / 9f, 9 / 16f};
    // geometry steps: {kind, ...}
    private static final int ROT_RIGHT = 1, ROT_LEFT = 2, FLIP_H = 3, FLIP_V = 4, CROP_STEP = 5;

    private static final class State {
        final List<float[]> ops = new ArrayList<>();
        final int[] adjust = new int[4];
        int filter;

        State copy() {
            State s = new State();
            s.ops.addAll(ops); // steps never change once made
            System.arraycopy(adjust, 0, s.adjust, 0, 4);
            s.filter = filter;
            return s;
        }

        boolean isDefault() {
            if (!ops.isEmpty() || filter != 0) return false;
            for (int a : adjust) if (a != 0) return false;
            return true;
        }
    }

    private File file;
    private Bitmap base, preview;
    private EditView view;
    private FrameLayout panel, stage, busy;
    private LinearLayout tabs;
    private ImageView undoButton, redoButton;
    private State cur = new State();
    private final List<State> undo = new ArrayList<>(), redo = new ArrayList<>();
    private int tool = -1, adjustIndex, shape;
    private boolean saving;

    @Override protected void onCreate(Bundle state) {
        Look.apply(this);
        super.onCreate(state);
        file = new File(getIntent().getStringExtra("path"));

        stage = new FrameLayout(this);
        stage.setFitsSystemWindows(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(4), dp(12), dp(4));
        top.addView(Ui.icon(this, R.drawable.ic_close, this::leave), dp(52), dp(52));
        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        undoButton = Ui.icon(this, R.drawable.ic_undo, this::undo);
        redoButton = Ui.icon(this, R.drawable.ic_redo, this::redo);
        top.addView(undoButton, dp(48), dp(48));
        top.addView(redoButton, dp(48), dp(48));
        LinearLayout.LayoutParams save = new LinearLayout.LayoutParams(-2, -2);
        save.leftMargin = dp(8);
        top.addView(Ui.pill(this, "Guardar", this::save), save);
        col.addView(top);

        view = new EditView(this);
        col.addView(view, new LinearLayout.LayoutParams(-1, 0, 1));

        panel = new FrameLayout(this);
        panel.setPadding(dp(12), dp(8), dp(12), dp(8));
        col.addView(panel, new LinearLayout.LayoutParams(-1, dp(132)));

        tabs = new LinearLayout(this);
        tabs.setGravity(Gravity.CENTER);
        tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
        tabs.setBackground(Ui.round(this, Look.bar(), 36));
        int[] icons = {R.drawable.ic_crop, R.drawable.ic_tune, R.drawable.ic_palette, R.drawable.ic_restore};
        for (int i = 0; i < 4; i++) {
            final int which = i;
            TextView t = Ui.text(this, TOOLS[i], 13, Look.text(), Gravity.CENTER);
            t.setCompoundDrawablesWithIntrinsicBounds(0, icons[i], 0, 0);
            t.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(Look.text()));
            t.setPadding(0, dp(8), 0, dp(4));
            t.setOnClickListener(v -> select(which));
            tabs.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
        }
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, dp(68));
        tl.setMargins(dp(12), 0, dp(12), dp(10));
        col.addView(tabs, tl);
        stage.addView(col, -1, -1);

        busy = new FrameLayout(this);
        busy.setBackgroundColor(0x99000000);
        busy.setClickable(true);
        ProgressBar bar = new ProgressBar(this);
        busy.addView(bar, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));
        busy.setVisibility(View.VISIBLE); // while the photo loads
        stage.addView(busy, -1, -1);
        setContentView(stage);
        updateHistory();

        new Thread(() -> {
            Bitmap b = null;
            try { b = Util.load(file, 2048); } catch (OutOfMemoryError ignored) { }
            final Bitmap loaded = b;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (loaded == null) {
                    Util.toast(this, "No se puede editar esta imagen");
                    finish();
                    return;
                }
                base = preview = shown = loaded;
                view.setBitmap(preview);
                busy.setVisibility(View.GONE);
                select(ADJUST);
            });
        }).start();
    }

    private int dp(float v) { return Ui.dp(this, v); }

    // ---- History ----

    private void push() {
        undo.add(cur.copy());
        if (undo.size() > 40) undo.remove(0);
        redo.clear();
        updateHistory();
    }

    private void undo() {
        if (undo.isEmpty() || base == null) return;
        redo.add(cur);
        cur = undo.remove(undo.size() - 1);
        changed();
    }

    private void redo() {
        if (redo.isEmpty() || base == null) return;
        undo.add(cur);
        cur = redo.remove(redo.size() - 1);
        changed();
    }

    /** After undo or redo: leave the crop frame, redraw and refresh the open panel. */
    private void changed() {
        if (view.isCropping()) view.stopCrop();
        rebuild();
        int t = tool == CROP ? ADJUST : tool;
        tool = -1;
        select(t);
    }

    private void updateHistory() {
        undoButton.setAlpha(undo.isEmpty() ? 0.35f : 1f);
        redoButton.setAlpha(redo.isEmpty() ? 0.35f : 1f);
    }

    /** Builds the picture from the original steps. */
    private void rebuild() {
        Bitmap old = preview;
        preview = apply(cur.ops, base);
        shown = null;
        if (old != null && old != base && old != preview) old.recycle();
        colors();
        updateHistory();
    }

    private static Bitmap apply(List<float[]> ops, Bitmap src) {
        Bitmap b = src;
        for (float[] op : ops) {
            Bitmap n;
            int kind = (int) op[0], w = b.getWidth(), h = b.getHeight();
            if (kind == CROP_STEP) {
                int l = Math.min(w - 1, Math.round(op[1] * w)), t = Math.min(h - 1, Math.round(op[2] * h));
                int r = Math.max(l + 1, Math.min(w, Math.round(op[3] * w))), bt = Math.max(t + 1, Math.min(h, Math.round(op[4] * h)));
                n = Bitmap.createBitmap(b, l, t, r - l, bt - t);
            } else {
                Matrix m = new Matrix();
                if (kind == ROT_RIGHT) m.postRotate(90);
                else if (kind == ROT_LEFT) m.postRotate(-90);
                else if (kind == FLIP_H) m.postScale(-1, 1);
                else m.postScale(1, -1);
                n = Bitmap.createBitmap(b, 0, 0, w, h, m, true);
            }
            if (b != src && n != b) b.recycle();
            b = n;
        }
        return b;
    }

    // ---- Color ----

    private static ColorMatrix shift(float contrast, float bright) {
        float t = 128 * (1 - contrast) + bright;
        return new ColorMatrix(new float[]{contrast, 0, 0, 0, t, 0, contrast, 0, 0, t, 0, 0, contrast, 0, t, 0, 0, 0, 1, 0});
    }

    private static ColorMatrix scale(float r, float g, float b) {
        ColorMatrix m = new ColorMatrix();
        m.setScale(r, g, b, 1);
        return m;
    }

    private static ColorMatrix filterMatrix(int f) {
        ColorMatrix m = new ColorMatrix();
        switch (f) {
            case 1: m.setSaturation(0); break;
            case 2: m.setSaturation(0); m.postConcat(scale(1.1f, 0.95f, 0.75f)); break;
            case 3: m.postConcat(scale(0.9f, 1f, 1.15f)); break;
            case 4: m.postConcat(scale(1.12f, 1.02f, 0.86f)); break;
            case 5: m.setSaturation(0.6f); m.postConcat(scale(1.08f, 0.98f, 0.82f)); m.postConcat(shift(0.9f, 12)); break;
            case 6: m.setSaturation(1.5f); break;
            case 7: m.postConcat(shift(0.85f, 18)); break;
            default: break;
        }
        return m;
    }

    private static ColorMatrix colorMatrix(State s) {
        ColorMatrix m = filterMatrix(s.filter);
        if (s.adjust[2] != 0) {
            ColorMatrix x = new ColorMatrix();
            x.setSaturation(1 + s.adjust[2] / 100f);
            m.postConcat(x);
        }
        if (s.adjust[0] != 0 || s.adjust[1] != 0) m.postConcat(shift(1 + s.adjust[1] / 100f, s.adjust[0] * 1.2f));
        if (s.adjust[3] != 0) {
            float w = s.adjust[3] / 100f;
            m.postConcat(scale(1 + 0.2f * w, 1 + 0.03f * w, 1 - 0.2f * w));
        }
        return m;
    }

    private static boolean plain(State s) {
        if (s.filter != 0) return false;
        for (int a : s.adjust) if (a != 0) return false;
        return true;
    }

    private Bitmap sketched, sketchSource;
    private int sketchStyle;

    private void colors() {
        Bitmap want = preview;
        if (cur.filter >= Sketch.PENCIL && preview != null) {
            if (sketched == null || sketchSource != preview || sketchStyle != cur.filter) {
                sketched = Sketch.make(preview, cur.filter);
                sketchSource = preview;
                sketchStyle = cur.filter;
            }
            want = sketched;
        }
        if (want != shown) { shown = want; view.setBitmap(want); }
        view.setColors(plain(cur) ? null : new ColorMatrixColorFilter(colorMatrix(cur)));
    }

    private Bitmap shown;

    // ---- Tools ----

    private void select(int which) {
        if (base == null) return;
        if (tool == CROP && which != CROP) view.stopCrop();
        tool = which;
        for (int i = 0; i < tabs.getChildCount(); i++)
            tabs.getChildAt(i).setBackground(i == which ? Ui.round(this, Look.active(), 32) : null);
        panel.removeAllViews();
        if (which == CROP) {
            panel.addView(cropPanel(), -1, -1);
            view.startCrop(shapeRatio());
        } else if (which == ADJUST) panel.addView(adjustPanel(), -1, -1);
        else if (which == FILTER) panel.addView(filterPanel(), -1, -1);
        else panel.addView(rotatePanel(), -1, -1);
    }

    private float shapeRatio() { return SHAPE_RATIO[shape] < 0 ? view.bitmapRatio() : SHAPE_RATIO[shape]; }

    private TextView chip(String s, boolean on) {
        TextView t = Ui.text(this, s, 14, on ? Color.WHITE : Look.text(), Gravity.CENTER);
        t.setBackground(Ui.round(this, on ? Ui.BLUE : Look.card(), 20));
        t.setPadding(dp(16), dp(8), dp(16), dp(8));
        return t;
    }

    private HorizontalScrollView chips(String[] names, int selected, java.util.function.IntConsumer pick) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        TextView[] all = new TextView[names.length];
        for (int i = 0; i < names.length; i++) {
            final int index = i;
            TextView t = chip(names[i], i == selected);
            all[i] = t;
            t.setOnClickListener(v -> {
                for (int k = 0; k < all.length; k++) {
                    all[k].setTextColor(k == index ? Color.WHITE : Look.text());
                    all[k].setBackground(Ui.round(this, k == index ? Ui.BLUE : Look.card(), 20));
                }
                pick.accept(index);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(8);
            row.addView(t, lp);
        }
        scroll.addView(row);
        return scroll;
    }

    private View cropPanel() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(chips(SHAPES, shape, i -> {
            shape = i;
            view.setRatio(shapeRatio());
        }));
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        TextView no = Ui.text(this, "Cancelar", 16, Look.text(), Gravity.CENTER);
        no.setPadding(dp(24), dp(12), dp(24), dp(12));
        no.setOnClickListener(v -> select(ADJUST));
        row.addView(no);
        row.addView(Ui.pill(this, "Aplicar recorte", this::applyCrop));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, 0, 1);
        col.addView(row, lp);
        return col;
    }

    private void applyCrop() {
        float[] r = view.relativeCrop();
        boolean whole = r[0] < 0.004f && r[1] < 0.004f && r[2] > 0.996f && r[3] > 0.996f;
        if (!whole) {
            push();
            cur.ops.add(new float[]{CROP_STEP, r[0], r[1], r[2], r[3]});
            view.stopCrop();
            rebuild();
        }
        select(ADJUST);
    }

    private View adjustPanel() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView value = Ui.text(this, "", 14, Look.text(), Gravity.CENTER);
        SeekBar slider = new SeekBar(this);
        slider.setMax(200);
        slider.setProgress(cur.adjust[adjustIndex] + 100);
        value.setText(String.valueOf(cur.adjust[adjustIndex]));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (!user) return;
                cur.adjust[adjustIndex] = p - 100;
                value.setText(String.valueOf(p - 100));
                colors();
            }
            public void onStartTrackingTouch(SeekBar s) { push(); }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        col.addView(chips(ADJUSTS, adjustIndex, i -> {
            adjustIndex = i;
            slider.setProgress(cur.adjust[i] + 100);
            value.setText(String.valueOf(cur.adjust[i]));
        }));
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(slider, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(value, new LinearLayout.LayoutParams(dp(44), -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, 0, 1);
        col.addView(row, lp);
        return col;
    }

    private View filterPanel() {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        int h = dp(64), w = Math.max(1, Math.round(h * base.getWidth() / (float) base.getHeight()));
        Bitmap small = Bitmap.createScaledBitmap(base, Math.min(w, dp(96)), h, true);
        FrameLayout[] frames = new FrameLayout[FILTERS.length];
        for (int i = 0; i < FILTERS.length; i++) {
            final int index = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            FrameLayout frame = new FrameLayout(this);
            frame.setPadding(dp(2), dp(2), dp(2), dp(2));
            frames[i] = frame;
            ImageView im = new ImageView(this);
            im.setImageBitmap(small);
            im.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if (i >= Sketch.PENCIL) im.setImageBitmap(Sketch.make(small, i));
            else if (i > 0) im.setColorFilter(new ColorMatrixColorFilter(filterMatrix(i)));
            frame.addView(im, dp(64), dp(64));
            item.addView(frame);
            item.addView(Ui.text(this, FILTERS[i], 12, Look.text(), Gravity.CENTER));
            item.setOnClickListener(v -> {
                if (cur.filter == index) return;
                push();
                cur.filter = index;
                colors();
                for (int k = 0; k < frames.length; k++) frames[k].setBackground(k == index ? border() : null);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(10);
            row.addView(item, lp);
        }
        frames[cur.filter].setBackground(border());
        scroll.addView(row);
        return scroll;
    }

    private GradientDrawable border() {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(6));
        g.setStroke(dp(2), Ui.BLUE);
        return g;
    }

    private View rotatePanel() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        String[] names = {"Girar izq.", "Girar der.", "Espejo", "Voltear"};
        int[] kinds = {ROT_LEFT, ROT_RIGHT, FLIP_H, FLIP_V};
        for (int i = 0; i < 4; i++) {
            final int kind = kinds[i];
            TextView t = chip(names[i], false);
            t.setOnClickListener(v -> {
                push();
                cur.ops.add(new float[]{kind});
                rebuild();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMargins(dp(4), 0, dp(4), 0);
            row.addView(t, lp);
        }
        return row;
    }

    // ---- Leaving and saving ----

    private void leave() {
        if (saving) return;
        if (cur.isDefault() && undo.isEmpty()) finish();
        else Util.confirm(this, "¿Descartar los cambios?", this::finish);
    }

    @Override public void onBackPressed() {
        if (saving) return;
        if (view.isCropping()) select(ADJUST); else leave();
    }

    private void save() {
        if (saving || base == null) return;
        if (view.isCropping()) applyCrop();
        if (cur.isDefault()) {
            Util.toast(this, "No hay cambios que guardar");
            return;
        }
        String n = file.getName().toLowerCase(Locale.ROOT);
        boolean canReplace = n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png");
        String[] options = canReplace ? new String[]{"Guardar una copia", "Reemplazar la original"}
                : new String[]{"Guardar una copia"};
        new AlertDialog.Builder(this).setTitle("Guardar").setItems(options, (d, i) -> {
            if (i == 1) Util.confirm(this, "La foto original se sustituirá y no se podrá recuperar. ¿Continuar?",
                    () -> write(true));
            else write(false);
        }).show();
    }

    private void write(boolean replace) {
        saving = true;
        busy.setVisibility(View.VISIBLE);
        final State s = cur.copy();
        new Thread(() -> {
            File out = null;
            try {
                Bitmap result;
                try {
                    result = render(s, 4096);
                } catch (OutOfMemoryError e) {
                    result = render(s, 2048);
                }
                out = store(result, replace);
            } catch (Throwable e) {
                out = null;
            }
            final File done = out;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                saving = false;
                busy.setVisibility(View.GONE);
                if (done == null) {
                    Util.toast(this, "No se pudo guardar");
                    return;
                }
                Util.toast(this, replace ? "Foto reemplazada" : "Copia guardada");
                setResult(RESULT_OK, new Intent().putExtra("path", done.getPath()));
                finish();
            });
        }).start();
    }

    /** Same steps as the preview, from the full-size original. */
    private Bitmap render(State s, int side) {
        Bitmap full = Util.load(file, side);
        if (full == null) throw new IllegalStateException();
        Bitmap shaped = apply(s.ops, full);
        if (shaped != full) full.recycle();
        if (s.filter >= Sketch.PENCIL) {
            Bitmap drawn = Sketch.make(shaped, s.filter);
            shaped.recycle();
            shaped = drawn;
        }
        if (plain(s)) return shaped;
        Bitmap out = Bitmap.createBitmap(shaped.getWidth(), shaped.getHeight(), Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setColorFilter(new ColorMatrixColorFilter(colorMatrix(s)));
        new Canvas(out).drawBitmap(shaped, 0, 0, p);
        shaped.recycle();
        return out;
    }

    private File store(Bitmap bmp, boolean replace) throws IOException {
        String n = file.getName();
        boolean png = n.toLowerCase(Locale.ROOT).endsWith(".png");
        int dot = n.lastIndexOf('.');
        File target = replace ? file : Util.unique(file.getParentFile(),
                (dot > 0 ? n.substring(0, dot) : n) + "_editada" + (png ? ".png" : ".jpg"));
        File temp = new File(file.getParentFile(), "." + System.nanoTime() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(temp)) {
            if (!bmp.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 95, o))
                throw new IOException();
        } catch (IOException e) {
            temp.delete();
            throw e;
        }
        if (!temp.renameTo(target)) {
            temp.delete();
            throw new IOException();
        }
        Util.scan(this, target);
        return target;
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        // Bitmaps are left for the garbage collector: a save thread may still be reading them.
    }
}
