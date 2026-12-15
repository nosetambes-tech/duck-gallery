package com.duck.gallery;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.List;

public class ViewerActivity extends Activity {
    static List<File> sequence; // photos in the order shown on screen
    private File file;
    private ImageView image;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        file = new File(state != null ? state.getString("path") : getIntent().getStringExtra("path"));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        image = new ImageView(this);
        root.addView(image, new LinearLayout.LayoutParams(-1, 0, 1));

        // Swipe left/right to change photo.
        GestureDetector g = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                if (Math.abs(vx) > Math.abs(vy)) step(vx < 0 ? 1 : -1);
                return true;
            }
        });
        image.setOnTouchListener((v, e) -> g.onTouchEvent(e));

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.addView(Util.button(this, "Editar", () ->
                startActivityForResult(new Intent(this, EditorActivity.class).putExtra("path", file.getPath()), 1)));
        bar.addView(Util.button(this, "Mover", () -> Util.pickFolder(this, Util.ROOT, dest -> {
            if (Util.move(this, file, dest)) finish();
            else Util.toast(this, "No se pudo mover");
        })));
        bar.addView(Util.button(this, "Borrar", () -> Util.confirm(this, "¿Borrar esta foto para siempre?", () -> {
            Util.delete(this, file);
            finish();
        })));
        root.addView(bar);
        setContentView(root);
        show();
    }

    private void show() { image.setImageBitmap(Util.load(file, 2048)); }

    private void step(int by) {
        List<File> all = sequence != null && sequence.contains(file) ? sequence : Util.images(file.getParentFile());
        int i = all.indexOf(file) + by;
        if (i >= 0 && i < all.size()) { file = all.get(i); show(); }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("path", file.getPath());
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (result == RESULT_OK && data != null) {
            file = new File(data.getStringExtra("path"));
            show();
        }
    }
}
