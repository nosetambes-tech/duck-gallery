package com.duck.gallery;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.*;

public class ViewerActivity extends Activity {
    static List<File> sequence; // photos in the order shown on screen
    private File file;
    private ImageView image;
    private VideoView video;
    private LinearLayout bar;
    private List<File> order;
    private boolean counted;
    private boolean vault, child, seeking, wasPlaying;
    private MediaController controls;
    private View touch;
    private TextView seekLabel;
    private LinearLayout seekBox;
    private ImageView seekPreview;
    private android.media.MediaMetadataRetriever frames;
    private final ExecutorService framePool = Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicInteger frameWanted = new java.util.concurrent.atomic.AtomicInteger(-1);
    private float downX;
    private int seekFrom;

    // Decoding happens off the main thread, with the neighbours loaded ahead of time.
    private final LruCache<String, Bitmap> cache =
            new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 7)) {
                @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
            };
    private final ExecutorService loader = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new LinkedBlockingDeque<Runnable>() {
                @Override public boolean offer(Runnable r) { return offerFirst(r); }
            });

    @Override protected void onCreate(Bundle state) {
        Look.apply(this);
        super.onCreate(state);
        file = new File(state != null ? state.getString("path") : getIntent().getStringExtra("path"));
        vault = Vault.inVault(file);
        if (vault && !Vault.isUnlocked()) { finish(); return; }
        if (vault) {
            Vault.opened();
            counted = true;
            // No screenshots, and a blank card in the recent apps list.
            if (Vault.secure(this)) getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);

        FrameLayout stage = new FrameLayout(this);
        image = new ZoomImageView(this, by -> step(by));
        video = new VideoView(this);
        stage.addView(image, -1, -1);
        stage.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        touch = new View(this);
        stage.addView(touch, -1, -1);
        seekLabel = new TextView(this);
        seekLabel.setTextColor(Color.WHITE);
        seekLabel.setTextSize(28);
        seekLabel.setGravity(Gravity.CENTER);
        seekLabel.setBackground(Ui.round(this, 0xAA000000, 18));
        seekLabel.setPadding(Ui.dp(this, 20), Ui.dp(this, 10), Ui.dp(this, 20), Ui.dp(this, 10));
        seekPreview = new ImageView(this);
        seekPreview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        seekPreview.setBackground(Ui.round(this, 0xFF000000, 14));
        seekPreview.setClipToOutline(true);
        seekBox = new LinearLayout(this);
        seekBox.setOrientation(LinearLayout.VERTICAL);
        seekBox.setGravity(Gravity.CENTER_HORIZONTAL);
        seekBox.addView(seekPreview, new LinearLayout.LayoutParams(Ui.dp(this, 260), Ui.dp(this, 160)));
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-2, -2);
        ll.topMargin = Ui.dp(this, 10);
        seekBox.addView(seekLabel, ll);
        seekBox.setVisibility(View.GONE);
        stage.addView(seekBox, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        controls = new MediaController(this);
        controls.setAnchorView(video);
        video.setMediaController(controls);
        video.setOnPreparedListener(p -> video.start());
        video.setOnErrorListener((p, what, extra) -> {
            Util.toast(this, "No se pudo reproducir este video");
            return true;
        });

        // Swipe left/right to change photo.
        GestureDetector g = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            private float ax, ay;
            private boolean stepped;
            @Override public boolean onDown(MotionEvent e) { ax = 0; ay = 0; stepped = false; return true; }
            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                ax += dx; ay += dy;
                // with high sensitivity a short slide is enough to change photo
                if (Look.sens > 1.01f && !stepped && Math.abs(ax) > Ui.dp(ViewerActivity.this, 110) / Look.sens && Math.abs(ax) > Math.abs(ay) * 1.5f) {
                    stepped = true;
                    step(ax > 0 ? 1 : -1);
                }
                return false;
            }
            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                if (!stepped && Math.abs(vx) > Math.abs(vy) && Look.flingOk(vx)) { stepped = true; step(vx < 0 ? 1 : -1); }
                return true;
            }
        });

        // Videos: swipe to change, tap for the controls, hold and slide to go forward or back.
        GestureDetector vg = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapUp(MotionEvent e) {
                if (controls.isShowing()) controls.hide(); else controls.show();
                return true;
            }
            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                if (Math.abs(vx) > Math.abs(vy) && Look.flingOk(vx)) step(vx < 0 ? 1 : -1);
                return true;
            }
            @Override public void onLongPress(MotionEvent e) {
                seeking = true;
                seekFrom = video.getCurrentPosition();
                wasPlaying = video.isPlaying();
                if (wasPlaying) video.pause();
                seekBox.setVisibility(View.VISIBLE);
                seekLabel.setText(clock(seekFrom) + " / " + clock(video.getDuration()));
                openFrames();
                previewFrame(seekFrom);
                touch.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            }
        });
        touch.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) downX = e.getX();
            boolean r = vg.onTouchEvent(e);
            if (seeking) {
                int dur = Math.max(1, video.getDuration());
                int action = e.getActionMasked();
                if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
                    // a full width of the screen is up to 90 seconds
                    float span = Math.min(dur, 90_000);
                    int to = (int) Math.max(0, Math.min(dur, seekFrom + (e.getX() - downX) / Math.max(1, v.getWidth()) * span));
                    seekLabel.setText(clock(to) + " / " + clock(dur));
                    previewFrame(to);
                    if (action == MotionEvent.ACTION_UP) video.seekTo(to);
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    seeking = false;
                    seekBox.setVisibility(View.GONE);
                    closeFrames();
                    if (wasPlaying) video.start();
                }
            }
            return true;
        });

        bar = new LinearLayout(this);
        root.addView(bar);
        setContentView(root);
        show();
    }

    @Override protected void onResume() {
        super.onResume();
        child = false;
        if (vault && Vault.expired()) {
            Vault.relock = true;
            finish();
            return;
        }
        Vault.back();
    }

    @Override protected void onStop() {
        super.onStop();
        // Leaving the app while a vault file is open closes it, and the vault with it.
        if (vault && !child && !isFinishing() && !isChangingConfigurations()) Vault.left();
    }

    @Override protected void onDestroy() {
        if (counted) Vault.closed();
        closeFrames();
        framePool.shutdown();
        loader.shutdownNow();
        super.onDestroy();
    }

    private void buttons() {
        bar.removeAllViews();
        if (vault) {
            add("Sacar", R.drawable.ic_restore, () -> VaultAuth.confirm(this, "Confirma para sacar el archivo", () -> export(true)));
            add("Exportar", R.drawable.ic_copy, () -> VaultAuth.confirm(this, "Confirma para exportar una copia", () -> export(false)));
            add("Eliminar", R.drawable.ic_trash, () -> {
                if (Vault.useTrash(this)) Util.confirm(this, "¿Enviar a la papelera de la bóveda?", () -> {
                    Vault.toTrash(Collections.singletonList(file));
                    finish();
                });
                else Util.confirm(this, "¿Eliminar para siempre? No se puede recuperar.", () -> {
                    Vault.destroy(Collections.singletonList(file));
                    finish();
                });
            });
            return;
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
        if (!Util.isVideo(file) && !Util.isGif(file)) add("Editar", R.drawable.ic_edit, () -> {
            child = true;
            startActivityForResult(new Intent(this, EditorActivity.class).putExtra("path", file.getPath()), 1);
        });
        add("Borrar", R.drawable.ic_trash, () -> Util.confirmTrash(this, Collections.singletonList(file), () -> {
            if (Util.delete(this, Collections.singletonList(file)) == 0) finish();
            else Util.toast(this, "No se pudo borrar");
        }));
        add("Más", R.drawable.ic_more, () -> {
            Ui.Menu m = new Ui.Menu(this).title("Más opciones");
            m.add("Enviar", R.drawable.ic_send, () -> Shares.ask(this, Collections.singletonList(file),
                    () -> Shares.send(this, Collections.singletonList(file))));
            m.add("Enviar por Bluetooth", R.drawable.ic_bluetooth, () -> BtHub.sendFiles(this, Collections.singletonList(file)));
            m.add("Mover", R.drawable.ic_move, () -> MovePicker.show(this, Collections.singletonList(file), dest -> {
                if (Util.move(this, file, dest)) finish();
                else Util.toast(this, "No se pudo mover");
            }));
            m.add("Información y metadatos", R.drawable.ic_info, () -> InfoActivity.start(this, file));
            m.add("Analizar metadatos", R.drawable.ic_info, () -> startActivity(new Intent(this, MetaLabActivity.class).putExtra("path", file.getPath())));
            if (!Util.isVideo(file)) m.add("Poner clave", R.drawable.ic_lock, this::lockPhoto);
            m.show();
        });
    }

    private void export(boolean remove) {
        final File target = file;
        final Vault.Added[] res = new Vault.Added[1];
        Work.run(this, "Desencriptando…", p -> res[0] = Vault.export(this, Collections.singletonList(target), remove, p), err -> {
            Vault.Added r = res[0];
            if (r != null && r.ok > 0) {
                Library.stale = true;
                Util.toast(this, remove ? "Devuelto a su álbum" : "Copia exportada a su álbum");
                if (remove) finish();
            } else Util.toast(this, "No se pudo exportar" + (r != null && r.error != null ? ": " + r.error : ""));
        });
    }

    private void lockPhoto() {
        new Dlg(this).setTitle("Poner clave a la foto")
                .setMessage("La foto se queda en su álbum, borrosa y con candado. Elige cómo será la clave.")
                .setIcon(R.drawable.ic_lock)
                .setItems(new CharSequence[]{"Palabras", "Números", "Patrón"}, (d, which) -> askCode(which + 1, null))
                .setNegativeButton("Cancelar", null).show();
    }

    private void askCode(int method, String first) {
        final Dialog[] box = new Dialog[1];
        View input = SecretInput.create(this, method, code -> {
            if (box[0] != null) box[0].dismiss();
            if (!SecretInput.longEnough(method, code)) {
                Util.toast(this, method == Vault.PATTERN ? "Une al menos 4 puntos" : "Usa al menos 4 caracteres");
                askCode(method, null);
            } else if (first == null) askCode(method, code);
            else if (!first.equals(code)) {
                Util.toast(this, "Las claves no coinciden");
                askCode(method, null);
            } else doLock(method, code);
        });
        FrameLayout holder = new FrameLayout(this);
        holder.addView(input, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        box[0] = new Dlg(this).setTitle(first == null ? "Elige tu clave" : "Repite la clave")
                .setMessage("Tipo: " + SecretInput.methodName(method) + ". Si la olvidas, la foto no se puede recuperar.")
                .setIcon(R.drawable.ic_lock).setView(holder).setCancelable(false)
                .setNegativeButton("Cancelar", null).show();
    }

    private void doLock(int method, String code) {
        Util.toast(this, "Protegiendo…");
        final File target = file;
        new Thread(() -> {
            try {
                PhotoLock.lock(this, target, method, code.toCharArray());
                Library.stale = true;
                runOnUiThread(() -> { Util.toast(this, "Foto protegida"); finish(); });
            } catch (Exception e) {
                runOnUiThread(() -> Util.toast(this, "No se pudo proteger: " + (e.getMessage() == null ? "error" : e.getMessage())));
            }
        }).start();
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

    /** Frame shown while sliding: the picture that is at that second. */
    private void openFrames() {
        closeFrames();
        try {
            frames = new android.media.MediaMetadataRetriever();
            if (vault) frames.setDataSource(Vault.reader(file)); else frames.setDataSource(file.getPath());
        } catch (RuntimeException | IOException e) {
            frames = null;
        }
    }

    private void closeFrames() {
        android.media.MediaMetadataRetriever r = frames;
        frames = null;
        frameWanted.set(-1);
        if (r != null) framePool.execute(() -> { try { r.release(); } catch (Exception ignored) { } });
    }

    private void previewFrame(int ms) {
        android.media.MediaMetadataRetriever r = frames;
        if (r == null) return;
        frameWanted.set(ms);
        final String key = file.getPath();
        framePool.execute(() -> {
            if (frameWanted.get() != ms) return; // a newer position is already waiting
            Bitmap b = null;
            try {
                long us = ms * 1000L;
                b = Build.VERSION.SDK_INT >= 27
                        ? r.getScaledFrameAtTime(us, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 520, 320)
                        : r.getFrameAtTime(us, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            } catch (RuntimeException ignored) { }
            final Bitmap shown = b;
            if (shown != null) runOnUiThread(() -> {
                if (!isDestroyed() && seeking && frameWanted.get() == ms && key.equals(file.getPath()))
                    seekPreview.setImageBitmap(shown);
            });
        });
    }

    private static String clock(int ms) {
        int s = Math.max(0, ms) / 1000;
        return String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private void show() {
        boolean isVideo = Util.isVideo(file);
        seeking = false;
        seekBox.setVisibility(View.GONE);
        closeFrames();
        touch.setVisibility(isVideo ? View.VISIBLE : View.GONE);
        if (controls != null && !isVideo) controls.hide();
        video.stopPlayback();
        video.setVisibility(isVideo ? View.VISIBLE : View.GONE);
        image.setVisibility(isVideo ? View.GONE : View.VISIBLE);
        if (isVideo) { if (vault) video.setVideoURI(VaultProvider.uri(file)); else video.setVideoPath(file.getPath()); }
        else {
            prefetch();
            if (!animate()) loadImage();
        }
        buttons();
    }

    private void loadImage() {
        final File f = file;
        final String key = f.getPath();
        Bitmap b = cache.get(key);
        if (b != null) {
            image.setImageBitmap(b);
            return;
        }
        image.setImageDrawable(null);
        loader.execute(() -> {
            Bitmap r = Util.load(f, 2048);
            if (r == null) {
                runOnUiThread(() -> { if (!isDestroyed()) Util.toast(this, "No se pudo abrir esta imagen"); });
                return;
            }
            cache.put(key, r);
            runOnUiThread(() -> { if (!isDestroyed() && key.equals(file.getPath())) image.setImageBitmap(r); });
        });
    }

    /** Loads the next and previous photo so swiping feels instant. */
    private void prefetch() {
        for (int by = -1; by <= 1; by += 2) {
            File n = neighbor(by);
            if (n == null || Util.isVideo(n) || Util.isGif(n) || cache.get(n.getPath()) != null) continue;
            loader.execute(() -> {
                if (cache.get(n.getPath()) != null) return;
                Bitmap r = Util.load(n, 2048);
                if (r != null) cache.put(n.getPath(), r);
            });
        }
    }

    private boolean animate() {
        if (vault || !Util.isGif(file) || Build.VERSION.SDK_INT < 28) return false;
        try {
            Drawable d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file));
            image.setImageDrawable(d);
            if (d instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) d).start();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private List<File> order() {
        if (order == null) order = sequence != null && sequence.contains(file) ? sequence : Util.media(file.getParentFile());
        return order;
    }

    private File neighbor(int by) {
        List<File> all = order();
        for (int i = all.indexOf(file) + by; i >= 0 && i < all.size(); i += by)
            if (all.get(i).exists()) return all.get(i);
        return null;
    }

    private void step(int by) {
        File n = neighbor(by);
        if (n != null) {
            file = n;
            show();
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("path", file.getPath());
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (result == RESULT_OK && data != null) {
            cache.remove(file.getPath()); // the file may have been replaced
            file = new File(data.getStringExtra("path"));
            cache.remove(file.getPath());
            order = null;
            show();
        }
    }
}
