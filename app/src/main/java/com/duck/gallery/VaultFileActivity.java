package com.duck.gallery;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.text.format.Formatter;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.*;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;

/**
 * Opens a vault file that is not a picture or a video (audio, PDF, text, or anything else), decrypting only in memory:
 * audio streams from the encrypted file, PDF pages are drawn from a memory-only file descriptor, text is read into a view.
 * Anything else can only be exported, after the code is confirmed.
 */
public class VaultFileActivity extends Activity {
    private File file;
    private boolean counted, child;
    private MediaPlayer player;
    private VaultCrypto.Reader audioSource;
    private PdfRenderer pdf;
    private ParcelFileDescriptor pdfFd;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Runnable tick;

    static void open(Activity a, File f) {
        a.startActivity(new Intent(a, VaultFileActivity.class).putExtra("path", f.getPath()));
    }

    private int dp(float v) { return Ui.dp(this, v); }
    private int grey() { return Look.light ? 0xFF666666 : 0xFF9A9A9A; }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        file = new File(getIntent().getStringExtra("path") == null ? "/" : getIntent().getStringExtra("path"));
        if (!Vault.inVault(file) || !Vault.isUnlocked()) { finish(); return; }
        Vault.opened();
        counted = true;
        if (Vault.secure(this)) getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(Look.background());
        setContentView(root);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(4), dp(8), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, this::finish), dp(48), dp(48));
        TextView t = Ui.text(this, Vault.nameOf(file), 17, Look.text(), Gravity.START);
        t.setTypeface(Look.bold());
        t.setSingleLine();
        t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        t.setPadding(dp(6), 0, dp(6), 0);
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(Ui.icon(this, R.drawable.ic_copy, () -> exportCopy(false)), dp(48), dp(48));
        root.addView(top, -1, dp(52));

        FrameLayout body = new FrameLayout(this);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        int kind = Vault.kind(file);
        try {
            if (kind == Vault.AUDIO) audio(body);
            else if (kind == Vault.PDF) pdf(body);
            else if (kind == Vault.TEXT) text(body);
            else plain(body);
        } catch (Exception e) {
            body.removeAllViews();
            plain(body);
            Util.toast(this, "No se pudo abrir: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ kinds

    private void card(FrameLayout body, String headline, String sub, View extra) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(24), dp(24), dp(24), dp(24));
        TextView ext = Ui.text(this, extension(), 30, Color.WHITE, Gravity.CENTER);
        ext.setTypeface(Look.bold());
        ext.setBackground(Ui.round(this, Ui.BLUE, 30));
        c.addView(ext, dp(110), dp(110));
        TextView h = Ui.text(this, headline, 18, Look.text(), Gravity.CENTER);
        h.setTypeface(Look.bold());
        h.setPadding(0, dp(18), 0, dp(4));
        c.addView(h);
        c.addView(Ui.text(this, sub, 13, grey(), Gravity.CENTER));
        if (extra != null) c.addView(extra);
        body.addView(c, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
    }

    private String extension() {
        String n = Vault.nameOf(file);
        int dot = n.lastIndexOf('.');
        return dot >= 0 && dot < n.length() - 1 ? n.substring(dot + 1).toUpperCase(Locale.ROOT) : "?";
    }

    private String details() {
        VaultCrypto.Meta m = Vault.meta(file);
        return m == null ? "" : Formatter.formatFileSize(this, m.size) + "  ·  " + DateFormat.getDateInstance(DateFormat.MEDIUM, new Locale("es")).format(new Date(m.date));
    }

    private void plain(FrameLayout body) {
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.VERTICAL);
        buttons.setGravity(Gravity.CENTER);
        TextView note = Ui.text(this, "Este tipo de archivo no se puede mostrar aquí. Sigue cifrado: para usarlo tienes que exportar una copia.", 13, grey(), Gravity.CENTER);
        note.setPadding(0, dp(16), 0, dp(14));
        buttons.addView(note);
        buttons.addView(Ui.pill(this, "Exportar una copia", () -> exportCopy(false)));
        card(body, Vault.nameOf(file), details(), buttons);
    }

    private void audio(FrameLayout body) throws IOException {
        audioSource = Vault.reader(file);
        player = new MediaPlayer();
        player.setAudioAttributes(new AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).setUsage(AudioAttributes.USAGE_MEDIA).build());
        player.setDataSource(audioSource);
        player.prepare();
        final SeekBar seek = new SeekBar(this);
        seek.setMax(Math.max(1, player.getDuration()));
        final TextView time = Ui.text(this, "0:00 / " + clock(player.getDuration()), 13, grey(), Gravity.CENTER);
        final TextView play = Ui.pill(this, "▶  Reproducir", null);
        play.setOnClickListener(v -> {
            if (player == null) return;
            if (player.isPlaying()) { player.pause(); play.setText("▶  Reproducir"); }
            else { player.start(); play.setText("❚❚  Pausar"); }
        });
        player.setOnCompletionListener(mp -> { play.setText("▶  Reproducir"); seek.setProgress(0); });
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) { if (user && player != null) player.seekTo(p); }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        tick = new Runnable() {
            @Override public void run() {
                if (player == null) return;
                try {
                    seek.setProgress(player.getCurrentPosition());
                    time.setText(clock(player.getCurrentPosition()) + " / " + clock(player.getDuration()));
                } catch (IllegalStateException ignored) { }
                ui.postDelayed(this, 400);
            }
        };
        ui.post(tick);
        LinearLayout extra = new LinearLayout(this);
        extra.setOrientation(LinearLayout.VERTICAL);
        extra.setGravity(Gravity.CENTER_HORIZONTAL);
        extra.setPadding(0, dp(18), 0, 0);
        extra.addView(seek, new LinearLayout.LayoutParams(-1, -2));
        extra.addView(time);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-2, -2);
        pl.topMargin = dp(14);
        extra.addView(play, pl);
        card(body, Vault.nameOf(file), details(), extra);
    }

    private static String clock(int ms) {
        int s = Math.max(0, ms / 1000);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private void text(FrameLayout body) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        boolean cut = false;
        try (VaultCrypto.Reader r = Vault.reader(file); InputStream in = r.stream()) {
            byte[] buf = new byte[1 << 15];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (bo.size() + n > (1 << 20)) { bo.write(buf, 0, (1 << 20) - bo.size()); cut = true; break; }
                bo.write(buf, 0, n);
            }
        }
        ScrollView sv = new ScrollView(this);
        TextView tv = Ui.text(this, new String(bo.toByteArray(), StandardCharsets.UTF_8) + (cut ? "\n\n… (se muestra solo el primer megabyte)" : ""), 14, Look.text(), Gravity.START);
        tv.setPadding(dp(16), dp(10), dp(16), dp(20));
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        sv.addView(tv);
        body.addView(sv, -1, -1);
    }

    private void pdf(FrameLayout body) throws IOException {
        // A file descriptor backed by decryption in memory: nothing is written anywhere.
        pdfFd = getContentResolver().openFileDescriptor(VaultProvider.uri(file), "r");
        if (pdfFd == null) throw new IOException("bloqueada");
        pdf = new PdfRenderer(pdfFd);
        final int pages = pdf.getPageCount();
        final int width = getResources().getDisplayMetrics().widthPixels - dp(16);
        final LruCache<Integer, Bitmap> cache = new LruCache<>(4);
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setAdapter(new BaseAdapter() {
            public int getCount() { return pages; }
            public Object getItem(int i) { return i; }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup parent) {
                ImageView v = old instanceof ImageView ? (ImageView) old : new ImageView(VaultFileActivity.this);
                v.setAdjustViewBounds(true);
                v.setPadding(dp(8), dp(4), dp(8), dp(4));
                Bitmap b = cache.get(i);
                if (b == null) {
                    try {
                        synchronized (VaultFileActivity.this) {
                            if (pdf == null) return v;
                            PdfRenderer.Page p = pdf.openPage(i);
                            b = Bitmap.createBitmap(width, Math.max(1, (int) (width * (p.getHeight() / (float) p.getWidth()))), Bitmap.Config.ARGB_8888);
                            b.eraseColor(Color.WHITE);
                            p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            p.close();
                        }
                        cache.put(i, b);
                    } catch (Exception e) { b = null; }
                }
                v.setImageBitmap(b);
                return v;
            }
        });
        body.addView(list, -1, -1);
    }

    // ------------------------------------------------------------------ export

    private void exportCopy(boolean remove) {
        VaultAuth.exportWarn(this, remove, () -> {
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
        });
    }

    // ------------------------------------------------------------------ lifecycle (same rules as the photo viewer)

    @Override protected void onResume() {
        super.onResume();
        child = false;
        if (Vault.expired()) { Vault.relock = true; finish(); return; }
        Vault.back();
    }

    @Override protected void onStop() {
        super.onStop();
        if (player != null && player.isPlaying()) player.pause();
        if (!child && !isFinishing() && !isChangingConfigurations()) Vault.left();
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (player != null) { try { player.release(); } catch (Exception ignored) { } player = null; }
        if (audioSource != null) { try { audioSource.close(); } catch (Exception ignored) { } audioSource = null; }
        synchronized (this) {
            if (pdf != null) { try { pdf.close(); } catch (Exception ignored) { } pdf = null; }
        }
        if (pdfFd != null) { try { pdfFd.close(); } catch (Exception ignored) { } pdfFd = null; }
        if (counted) Vault.closed();
        super.onDestroy();
    }
}
