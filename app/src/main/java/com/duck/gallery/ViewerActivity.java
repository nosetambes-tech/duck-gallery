package com.duck.gallery;

import android.app.Activity;
import android.content.Intent;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;

public class ViewerActivity extends Activity {
    static List<File> sequence; // photos in the order shown on screen
    private File file;
    private ImageView image;
    private VideoView video;
    private LinearLayout bar;

    @Override protected void onCreate(Bundle state) {
        Look.apply(this);
        super.onCreate(state);
        file = new File(state != null ? state.getString("path") : getIntent().getStringExtra("path"));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);

        FrameLayout stage = new FrameLayout(this);
        image = new ImageView(this);
        video = new VideoView(this);
        stage.addView(image, -1, -1);
        stage.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        MediaController controls = new MediaController(this);
        controls.setAnchorView(video);
        video.setMediaController(controls);
        video.setOnPreparedListener(p -> video.start());

        // Swipe left/right to change photo.
        GestureDetector g = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                if (Math.abs(vx) > Math.abs(vy)) step(vx < 0 ? 1 : -1);
                return true;
            }
        });
        image.setOnTouchListener((v, e) -> g.onTouchEvent(e));

        bar = new LinearLayout(this);
        root.addView(bar);
        setContentView(root);
        show();
    }

    private void buttons() {
        bar.removeAllViews();
        if (Util.isVideo(file)) {
            // Videos can't be swiped over the player, so they get arrows.
            add("Anterior", R.drawable.ic_back, () -> step(-1));
        }
        if (Util.isVideo(file)) {
            add("Siguiente", R.drawable.ic_video, () -> step(1));
        }
        if (Store.inTrash(file)) {
            add("Restaurar", R.drawable.ic_restore, () -> {
                Store.restore(this, Collections.singletonList(file));
                finish();
            });
            add("Eliminar", R.drawable.ic_trash, () -> Util.confirm(this, "¿Eliminar para siempre?", () -> {
                Store.destroy(Collections.singletonList(file));
                finish();
            }));
            return;
        }
        boolean favorite = Store.isFavorite(file);
        add("Favorito", favorite ? R.drawable.ic_heart : R.drawable.ic_heart_line, () -> {
            Store.setFavorite(Collections.singletonList(file), !favorite);
            buttons();
        });
        if (!Util.isVideo(file) && !Util.isGif(file)) add("Editar", R.drawable.ic_edit, () ->
                startActivityForResult(new Intent(this, EditorActivity.class).putExtra("path", file.getPath()), 1));
        add("Mover", R.drawable.ic_move, () -> MovePicker.show(this, Collections.singletonList(file), dest -> {
            if (Util.move(this, file, dest)) finish();
            else Util.toast(this, "No se pudo mover");
        }));
        add("Borrar", R.drawable.ic_trash, () -> Util.confirm(this, "¿Enviar a la papelera?", () -> {
            if (Util.delete(this, Collections.singletonList(file)) == 0) finish();
            else Util.toast(this, "No se pudo borrar");
        }));
    }

    private void add(String name, int icon, Runnable run) {
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextSize(12);
        t.setTextColor(Look.text());
        t.setGravity(Gravity.CENTER);
        int pad = (int) (10 * getResources().getDisplayMetrics().density);
        t.setPadding(0, pad, 0, pad);
        t.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        t.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(Look.text()));
        t.setOnClickListener(v -> run.run());
        bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void show() {
        boolean isVideo = Util.isVideo(file);
        video.stopPlayback();
        video.setVisibility(isVideo ? View.VISIBLE : View.GONE);
        image.setVisibility(isVideo ? View.GONE : View.VISIBLE);
        if (isVideo) video.setVideoPath(file.getPath());
        else if (!animate()) image.setImageBitmap(Util.load(file, 2048));
        buttons();
    }

    private boolean animate() {
        if (!Util.isGif(file) || Build.VERSION.SDK_INT < 28) return false;
        try {
            Drawable d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file));
            image.setImageDrawable(d);
            if (d instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) d).start();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void step(int by) {
        List<File> all = sequence != null && sequence.contains(file) ? sequence : Util.media(file.getParentFile());
        for (int i = all.indexOf(file) + by; i >= 0 && i < all.size(); i += by) {
            if (all.get(i).exists()) {
                file = all.get(i);
                show();
                return;
            }
        }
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
