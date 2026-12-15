package com.duck.gallery;

import android.app.Activity;
import android.graphics.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.*;

public class EditorActivity extends Activity {
    private File file;
    private Bitmap original, current;
    private ImageView image;
    private SeekBar brightness;
    private int filter = 0; // 0 none, 1 black and white, 2 sepia

    @Override protected void onCreate(Bundle state) {
        Look.apply(this);
        super.onCreate(state);
        file = new File(getIntent().getStringExtra("path"));
        original = current = Util.load(file, 3000);
        if (current == null) {
            Util.toast(this, "No se puede editar esta imagen");
            finish();
            return;
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        image = new ImageView(this);
        image.setImageBitmap(current);
        root.addView(image, new LinearLayout.LayoutParams(-1, 0, 1));

        TextView label = new TextView(this);
        label.setText("Brillo");
        label.setGravity(Gravity.CENTER);
        root.addView(label);
        brightness = new SeekBar(this);
        brightness.setMax(200);
        brightness.setProgress(100);
        brightness.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) { applyColors(); }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        root.addView(brightness);

        root.addView(row(
                Util.button(this, "Girar", () -> {
                    Matrix m = new Matrix();
                    m.setRotate(90);
                    transform(m);
                }),
                Util.button(this, "Espejo", () -> {
                    Matrix m = new Matrix();
                    m.setScale(-1, 1);
                    transform(m);
                }),
                Util.button(this, "Recortar", () -> Util.confirm(this, "¿Recortar 10 % de cada borde?", () -> {
                    int x = current.getWidth() / 10, y = current.getHeight() / 10;
                    update(Bitmap.createBitmap(current, x, y, current.getWidth() - 2 * x, current.getHeight() - 2 * y));
                })),
                Util.button(this, "Cuadrado", () -> {
                    int s = Math.min(current.getWidth(), current.getHeight());
                    update(Bitmap.createBitmap(current, (current.getWidth() - s) / 2, (current.getHeight() - s) / 2, s, s));
                })));
        root.addView(row(
                Util.button(this, "B/N", () -> { filter = 1; applyColors(); }),
                Util.button(this, "Sepia", () -> { filter = 2; applyColors(); }),
                Util.button(this, "Original", () -> {
                    filter = 0;
                    brightness.setProgress(100);
                    update(original);
                    applyColors();
                }),
                Util.button(this, "Guardar", this::save)));
        setContentView(root);
    }

    private LinearLayout row(View... views) {
        LinearLayout r = new LinearLayout(this);
        for (View v : views) r.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
        return r;
    }

    private void transform(Matrix m) {
        update(Bitmap.createBitmap(current, 0, 0, current.getWidth(), current.getHeight(), m, true));
    }

    private void update(Bitmap b) {
        current = b;
        image.setImageBitmap(b);
    }

    private ColorMatrixColorFilter colors() {
        ColorMatrix m = new ColorMatrix();
        if (filter != 0) m.setSaturation(0);
        if (filter == 2) {
            ColorMatrix tint = new ColorMatrix();
            tint.setScale(1.1f, 0.95f, 0.75f, 1);
            m.postConcat(tint);
        }
        float b = brightness.getProgress() - 100;
        m.postConcat(new ColorMatrix(new float[]{
                1, 0, 0, 0, b,
                0, 1, 0, 0, b,
                0, 0, 1, 0, b,
                0, 0, 0, 1, 0}));
        return new ColorMatrixColorFilter(m);
    }

    private void applyColors() { image.setColorFilter(colors()); }

    /** Saves a copy, so the original photo is never lost. */
    private void save() {
        Bitmap out = Bitmap.createBitmap(current.getWidth(), current.getHeight(), Bitmap.Config.ARGB_8888);
        Paint p = new Paint();
        p.setColorFilter(colors());
        new Canvas(out).drawBitmap(current, 0, 0, p);
        String n = file.getName();
        boolean png = n.toLowerCase().endsWith(".png");
        int dot = n.lastIndexOf('.');
        File target = Util.unique(file.getParentFile(),
                (dot > 0 ? n.substring(0, dot) : n) + "_editada" + (png ? ".png" : ".jpg"));
        try (FileOutputStream s = new FileOutputStream(target)) {
            if (!out.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 95, s))
                throw new IOException();
        } catch (IOException e) {
            Util.toast(this, "No se pudo guardar");
            return;
        }
        Util.scan(this, target);
        Util.toast(this, "Copia guardada");
        setResult(RESULT_OK, getIntent().putExtra("path", target.getPath()));
        finish();
    }
}
