package com.duck.gallery;

import android.app.ActivityManager;
import android.app.Activity;
import android.content.Intent;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.os.*;
import android.util.LruCache;
import android.view.*;
import android.widget.*;

import org.json.*;

import java.io.*;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Reader for fixed pages: PDF (system renderer), CBZ and CBR comics. */
public class PageReaderActivity extends Activity {
    private ReadLib.Rec rec;
    private ReadLib.Marks marks;
    private ReadLib.Session session;
    private PdfRenderer renderer;
    private ParcelFileDescriptor pfd;
    private Comics comics;
    private boolean pdf;
    private int count, cur;
    private ZoomImageView image;
    private FrameLayout root;
    private LinearLayout top, bottom;
    private TextView titleView, pageView, loading;
    private SeekBar seek;
    private ImageView bmIcon;
    private boolean barsOn, draggingSeek, autoOn, started;
    private float lastX;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private LruCache<Integer, Bitmap> cache;
    private int targetW;
    private boolean lowRam;
    private int token;

    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        rec = ReadLib.byId(getIntent().getStringExtra("id"));
        if (rec == null) { finish(); return; }
        pdf = rec.format.equals("PDF");
        marks = ReadLib.marks(rec.id);
        session = new ReadLib.Session(rec);
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        lowRam = am != null && am.isLowRamDevice();
        int screenW = getResources().getDisplayMetrics().widthPixels;
        targetW = Math.min(lowRam ? (int) (screenW * 1.3f) : screenW * 2, 2400);
        long budget = Math.min(Runtime.getRuntime().maxMemory() / 6, 56L << 20);
        cache = new LruCache<Integer, Bitmap>((int) budget) { @Override protected int sizeOf(Integer k, Bitmap v) { return v.getByteCount(); } };
        buildUi();
        applyWindow();
        new Thread(() -> {
            try {
                if (pdf) {
                    pfd = ParcelFileDescriptor.open(new File(rec.path), ParcelFileDescriptor.MODE_READ_ONLY);
                    renderer = new PdfRenderer(pfd);
                    count = renderer.getPageCount();
                } else {
                    comics = Comics.open(new File(rec.path), new File(getCacheDir(), "read/" + rec.id), null);
                    count = comics.count();
                }
                if (count <= 0) throw new IOException("El documento no tiene páginas");
                runOnUiThread(this::ready);
            } catch (IOException | RuntimeException e) {
                String msg = e instanceof SecurityException ? "El PDF está protegido con contraseña" : String.valueOf(e.getMessage());
                runOnUiThread(() -> new Dlg(this).setTitle("No se pudo abrir").setMessage(msg).setPositiveButton("Cerrar", (d, w) -> finish()).setCancelable(false).show());
            }
        }).start();
    }

    private void ready() {
        started = true;
        loading.setVisibility(View.GONE);
        seek.setMax(Math.max(1, count - 1));
        cur = Math.max(0, Math.min(count - 1, rec.page));
        show(cur, 0);
    }

    @Override protected void onResume() { super.onResume(); if (session != null) session.resume(); applyWindow(); }

    @Override protected void onPause() {
        super.onPause();
        h.removeCallbacks(autoRun);
        if (session != null) session.pause(this);
        save();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        pool.shutdownNow();
        try { if (renderer != null) renderer.close(); if (pfd != null) pfd.close(); } catch (IOException | RuntimeException ignored) { }
        if (comics != null) comics.close();
        if (cache != null) cache.evictAll();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) { if (session != null) session.touch(); return super.dispatchTouchEvent(e); }

    @Override public void onBackPressed() { if (barsOn) showBars(false); else super.onBackPressed(); }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (ReadPrefs.volumeKeys(this) && (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP)) { go(code == KeyEvent.KEYCODE_VOLUME_DOWN ? 1 : -1); return true; }
        return super.onKeyDown(code, e);
    }

    @Override public boolean onKeyUp(int code, KeyEvent e) {
        if (ReadPrefs.volumeKeys(this) && (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP)) return true;
        return super.onKeyUp(code, e);
    }

    // ---------- preferences of this reader ----------
    private int bgChoice() { return ReadPrefs.p(this).getInt("pgBg", 0); }
    private boolean invert() { return ReadPrefs.p(this).getBoolean("pgInvert", false); }
    private boolean rtl() { return ReadPrefs.p(this).getBoolean("rtl_" + rec.id, false); }
    private static final int[] BGS = {0xFF000000, 0xFF2B2B2B, 0xFFFFFFFF, 0xFFF4ECD8};
    private static final String[] BG_NAMES = {"Negro", "Gris", "Blanco", "Sepia"};

    // ---------- UI ----------
    private void buildUi() {
        root = new FrameLayout(this);
        image = new ZoomImageView(this, by -> go(rtl() ? -by : by));
        image.setOnTouchListener((v, e) -> { if (e.getActionMasked() == MotionEvent.ACTION_DOWN) lastX = e.getX(); return false; });
        image.tap = () -> {
            if (barsOn) { showBars(false); return; }
            float w = image.getWidth();
            int dir = lastX < w * 0.3f ? -1 : lastX > w * 0.7f ? 1 : 0;
            if (dir == 0) showBars(true); else go(rtl() ? -dir : dir);
        };
        root.addView(image, -1, -1);
        loading = Ui.text(this, "Abriendo…", 15, 0xFF999999, Gravity.CENTER);
        root.addView(loading, -1, -1);

        top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(Look.topBar());
        top.setPadding(dp(4), statusBar(), dp(4), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, this::finish), dp(48), dp(48));
        titleView = Ui.text(this, rec.title, 16, Look.text(), Gravity.START | Gravity.CENTER_VERTICAL);
        titleView.setSingleLine();
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1));
        bmIcon = Ui.icon(this, R.drawable.ic_bookmark, this::toggleBookmark);
        top.addView(bmIcon, dp(48), dp(48));
        top.addView(Ui.icon(this, R.drawable.ic_more, this::toolsMenu), dp(48), dp(48));
        root.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setBackgroundColor(Look.bar());
        bottom.setPadding(dp(12), dp(6), dp(12), navBar() + dp(4));
        pageView = Ui.text(this, "", 13, 0xFF999999, Gravity.CENTER);
        bottom.addView(pageView);
        seek = new SeekBar(this);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) { if (user) pageView.setText("Página " + (v + 1) + " de " + count); }
            @Override public void onStartTrackingTouch(SeekBar s) { draggingSeek = true; }
            @Override public void onStopTrackingTouch(SeekBar s) { draggingSeek = false; show(s.getProgress(), 0); }
        });
        bottom.addView(seek, -1, dp(36));
        LinearLayout tools = new LinearLayout(this);
        tools.setGravity(Gravity.CENTER);
        tools.addView(Ui.icon(this, R.drawable.ic_pages, this::gotoDialog), dp(56), dp(48));
        tools.addView(Ui.icon(this, R.drawable.ic_bookmark, this::marksDialog), dp(56), dp(48));
        tools.addView(Ui.icon(this, R.drawable.ic_note, this::notesDialog), dp(56), dp(48));
        tools.addView(Ui.icon(this, R.drawable.ic_tune, this::settingsDialog), dp(56), dp(48));
        bottom.addView(tools);
        root.addView(bottom, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        top.setVisibility(View.GONE);
        bottom.setVisibility(View.GONE);
        setContentView(root);
        paint();
    }

    private int statusBar() { int r = getResources().getIdentifier("status_bar_height", "dimen", "android"); return r > 0 ? getResources().getDimensionPixelSize(r) : dp(24); }
    private int navBar() { int r = getResources().getIdentifier("navigation_bar_height", "dimen", "android"); return r > 0 ? getResources().getDimensionPixelSize(r) : 0; }

    private void paint() {
        root.setBackgroundColor(BGS[bgChoice()]);
        loading.setTextColor(bgChoice() == 2 || bgChoice() == 3 ? 0xFF555555 : 0xFFAAAAAA);
        if (invert()) {
            ColorMatrix cm = new ColorMatrix(new float[]{-1, 0, 0, 0, 255, 0, -1, 0, 0, 255, 0, 0, -1, 0, 255, 0, 0, 0, 1, 0});
            image.setColorFilter(new ColorMatrixColorFilter(cm));
        } else image.clearColorFilter();
    }

    private void applyWindow() {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        int br = ReadPrefs.brightness(this);
        lp.screenBrightness = br < 0 ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : Math.max(0.02f, br / 100f);
        getWindow().setAttributes(lp);
        int o = ReadPrefs.orient(this);
        setRequestedOrientation(o == 1 ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT : o == 2 ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        if (!barsOn) flags |= View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        getWindow().getDecorView().setSystemUiVisibility(flags);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
    }

    private void showBars(boolean on) {
        barsOn = on;
        top.setVisibility(on ? View.VISIBLE : View.GONE);
        bottom.setVisibility(on ? View.VISIBLE : View.GONE);
        applyWindow();
        updateBookmark();
    }

    // ---------- pages ----------
    private void go(int d) {
        if (!started) return;
        int n = cur + d;
        if (n < 0) { Util.toast(this, "Primera página"); return; }
        if (n >= count) { Util.toast(this, "Última página"); if (!rec.finished) { rec.finished = true; rec.progress = 1f; save(); } stopAuto(); return; }
        show(n, d);
    }

    private void show(int page, int dir) {
        cur = Math.max(0, Math.min(count - 1, page));
        final int my = ++token;
        rec.page = cur;
        rec.progress = count <= 1 ? 1f : cur / (float) (count - 1);
        if (cur == count - 1 && !rec.finished) { rec.finished = true; Util.toast(this, "Terminaste este libro 🎉"); }
        pageView.setText("Página " + (cur + 1) + " de " + count);
        if (!draggingSeek) seek.setProgress(cur);
        updateBookmark();
        Bitmap b = cache.get(cur);
        if (b != null) place(b, dir); else {
            final int pg = cur;
            pool.execute(() -> {
                Bitmap r = render(pg);
                runOnUiThread(() -> { if (r != null && !isDestroyed()) { if (my == token) place(r, dir); } else if (r == null && my == token) Util.toast(this, "No se pudo dibujar la página"); });
            });
        }
        prefetch(cur + 1);
        prefetch(cur - 1);
        long now = System.currentTimeMillis();
        if (now % 5 == 0) save();
    }

    private void place(Bitmap b, int dir) {
        int anim = ReadPrefs.anim(this);
        image.animate().cancel();
        image.setImageBitmap(b);
        if (dir == 0 || anim == 3) { image.setAlpha(1f); image.setTranslationX(0); return; }
        float sign = rtl() ? -dir : dir;
        if (anim == 1 || anim == 2) { image.setAlpha(0f); image.animate().alpha(1f).setDuration(anim == 1 ? 220 : 140).start(); }
        else { image.setTranslationX(sign * image.getWidth() * 0.35f); image.setAlpha(0.2f); image.animate().translationX(0).alpha(1f).setDuration(200).start(); }
    }

    private void prefetch(int p) {
        if (p < 0 || p >= count || cache.get(p) != null) return;
        pool.execute(() -> render(p));
    }

    private Bitmap render(int p) {
        Bitmap hit = cache.get(p);
        if (hit != null) return hit;
        try {
            Bitmap b;
            if (pdf) {
                synchronized (renderer) {
                    PdfRenderer.Page pg = renderer.openPage(p);
                    try {
                        float s = targetW / (float) Math.max(1, pg.getWidth());
                        int w = targetW, hh = Math.max(1, (int) (pg.getHeight() * s));
                        long px = (long) w * hh;
                        long cap = lowRam ? 3_000_000L : 6_000_000L;
                        if (px > cap) { float f = (float) Math.sqrt(cap / (double) px); w = (int) (w * f); hh = (int) (hh * f); }
                        b = Bitmap.createBitmap(w, hh, lowRam ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888);
                        b.eraseColor(Color.WHITE);
                        pg.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    } finally { pg.close(); }
                }
            } else {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                try (InputStream in = comics.page(p)) { BitmapFactory.decodeStream(in, null, o); }
                int s = 1;
                while (o.outWidth / (s * 2) >= targetW && o.outHeight / (s * 2) >= targetW) s *= 2;
                o = new BitmapFactory.Options();
                o.inSampleSize = s;
                if (lowRam) o.inPreferredConfig = Bitmap.Config.RGB_565;
                try (InputStream in = comics.page(p)) { b = BitmapFactory.decodeStream(in, null, o); }
                if (b == null) return null;
            }
            cache.put(p, b);
            return b;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            cache.evictAll();
            return null;
        }
    }

    private void save() {
        if (rec == null || !started) return;
        rec.opened = System.currentTimeMillis();
        ReadLib.save();
        ReadLib.saveMarks(rec.id, marks);
    }

    // ---------- bookmarks, notes ----------
    private JSONObject bookmarkAt(int p) {
        for (int i = 0; i < marks.bookmarks.length(); i++) { JSONObject o = marks.bookmarks.optJSONObject(i); if (o != null && o.optInt("page", -1) == p) return o; }
        return null;
    }

    private void updateBookmark() { if (bmIcon != null) bmIcon.setColorFilter(bookmarkAt(cur) != null ? Ui.BLUE : Look.text()); }

    private void toggleBookmark() {
        JSONObject o = bookmarkAt(cur);
        if (o != null) { ReadLib.removeAt(marks.bookmarks, o.optString("id")); Util.toast(this, "Marcador quitado"); }
        else {
            try { marks.bookmarks.put(new JSONObject().put("id", ReadLib.newId()).put("page", cur).put("text", "Página " + (cur + 1)).put("time", System.currentTimeMillis())); } catch (JSONException ignored) { }
            Util.toast(this, "Marcador guardado");
        }
        updateBookmark();
        save();
    }

    private void pageList(String title, JSONArray arr, boolean note) {
        List<JSONObject> l = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) l.add(arr.optJSONObject(i));
        Collections.sort(l, (a, b) -> a.optInt("page") - b.optInt("page"));
        if (l.isEmpty()) { new Dlg(this).setTitle(title).setMessage(note ? "No hay notas. Usa «Añadir nota a esta página»." : "No hay marcadores. Toca la cinta de arriba para guardar uno.").setPositiveButton("Cerrar", null).show(); return; }
        String[] items = new String[l.size()];
        for (int i = 0; i < items.length; i++) items[i] = "Pág. " + (l.get(i).optInt("page") + 1) + (note ? " — " + l.get(i).optString("text") : "");
        new Dlg(this).setTitle(title).setItems(items, (d, i) -> {
            JSONObject o = l.get(i);
            new Ui.Menu(this).title(items[i]).add("Ir a la página", R.drawable.ic_next, () -> { show(o.optInt("page"), 0); showBars(false); })
                    .add("Borrar", R.drawable.ic_trash, () -> { ReadLib.removeAt(arr, o.optString("id")); save(); updateBookmark(); }).show();
        }).setPositiveButton("Cerrar", null).show();
    }

    private void marksDialog() { pageList("Marcadores", marks.bookmarks, false); }

    private void notesDialog() {
        new Ui.Menu(this).title("Notas")
                .add("Añadir nota a esta página", R.drawable.ic_add, () -> {
                    EditText in = new EditText(this);
                    in.setHint("Tu nota");
                    in.setTextColor(Look.text());
                    in.setMinLines(2);
                    new Dlg(this).setTitle("Nota de la página " + (cur + 1)).setView(in).setPositiveButton("Guardar", (d, w) -> {
                        String t = in.getText().toString().trim();
                        if (t.isEmpty()) return;
                        try { marks.notes.put(new JSONObject().put("id", ReadLib.newId()).put("page", cur).put("text", t).put("time", System.currentTimeMillis())); } catch (JSONException ignored) { }
                        save();
                        Util.toast(this, "Nota guardada");
                    }).setNegativeButton("Cancelar", null).show();
                })
                .add("Ver todas las notas", R.drawable.ic_note, () -> pageList("Notas", marks.notes, true)).show();
    }

    private void gotoDialog() {
        EditText in = new EditText(this);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        in.setHint("1 – " + count);
        in.setTextColor(Look.text());
        new Dlg(this).setTitle("Ir a la página").setView(in).setPositiveButton("Ir", (d, w) -> {
            try { int p = Integer.parseInt(in.getText().toString().trim()); show(p - 1, 0); showBars(false); } catch (NumberFormatException e) { Util.toast(this, "Escribe un número"); }
        }).setNegativeButton("Cancelar", null).show();
    }

    // ---------- tools ----------
    private void toolsMenu() {
        Ui.Menu m = new Ui.Menu(this).title(rec.title)
                .add("Ir a la página…", R.drawable.ic_pages, this::gotoDialog)
                .add("Compartir esta página como imagen", R.drawable.ic_send, this::sharePage)
                .add(autoOn ? "Detener avance automático" : "Avance automático", R.drawable.ic_timer, () -> { if (autoOn) stopAuto(); else startAuto(); });
        if (pdf) m.add("Anotar o editar el PDF", R.drawable.ic_edit, () -> {
            File f = new File(rec.path);
            Intent i = new Intent(this, DocsActivity.class).setAction(Intent.ACTION_VIEW).setDataAndType(ArchiveProvider.uri(f), "application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        });
        m.line().add(rec.finished ? "Marcar como no terminado" : "Marcar como terminado", R.drawable.ic_check, () -> { rec.finished = !rec.finished; save(); Util.toast(this, rec.finished ? "Libro terminado" : "Libro en lectura"); })
                .add("Información", R.drawable.ic_info, () -> new Dlg(this).setTitle("Información")
                        .setMessage("Título: " + rec.title + "\nFormato: " + rec.format + "\nPáginas: " + count + "\nProgreso: " + Math.round(rec.progress * 100) + " %\nTiempo leído: " + ReaderActivity.fmtTime(rec.readSeconds) + "\nArchivo: " + rec.path
                                + (pdf ? "\n\nLos PDF se muestran como imagen: no admiten búsqueda de texto, resaltado ni lectura en voz alta aquí." : ""))
                        .setPositiveButton("Cerrar", null).show());
        m.show();
    }

    private void sharePage() {
        Bitmap b = cache.get(cur);
        if (b == null) { Util.toast(this, "La página aún se está dibujando"); return; }
        try {
            File dir = new File(getExternalFilesDir("clean"), "pages");
            dir.mkdirs();
            File f = new File(dir, "pagina_" + (cur + 1) + ".png");
            try (OutputStream os = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.PNG, 100, os); }
            Shares.send(this, Collections.singletonList(f));
        } catch (IOException | RuntimeException e) { Util.toast(this, "No se pudo preparar la imagen"); }
    }

    private final Runnable autoRun = new Runnable() {
        @Override public void run() {
            if (!autoOn) return;
            if (cur + 1 >= count) { stopAuto(); return; }
            go(rtl() ? 1 : 1);
            h.postDelayed(this, ReadPrefs.PAGE_SECS[ReadPrefs.speed(PageReaderActivity.this)] * 1000L);
        }
    };

    private void startAuto() {
        autoOn = true;
        if (session != null) session.keepAlive(true);
        h.removeCallbacks(autoRun);
        h.postDelayed(autoRun, ReadPrefs.PAGE_SECS[ReadPrefs.speed(this)] * 1000L);
        showBars(false);
        Util.toast(this, "Avance automático activado");
    }

    private void stopAuto() { autoOn = false; h.removeCallbacks(autoRun); if (session != null) session.keepAlive(false); }

    // ---------- settings ----------
    private HorizontalScrollView chips(String[] names, int sel, java.util.function.IntConsumer pick) {
        HorizontalScrollView sv = new HorizontalScrollView(this);
        sv.setHorizontalScrollBarEnabled(false);
        LinearLayout l = new LinearLayout(this);
        TextView[] tv = new TextView[names.length];
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            tv[i] = Ui.text(this, names[i], 13, i == sel ? Color.WHITE : Look.text(), Gravity.CENTER);
            tv[i].setBackground(Ui.round(this, i == sel ? Ui.BLUE : Look.card(), 16));
            tv[i].setPadding(dp(14), dp(8), dp(14), dp(8));
            tv[i].setOnClickListener(v -> {
                for (int j = 0; j < tv.length; j++) { tv[j].setTextColor(j == k ? Color.WHITE : Look.text()); tv[j].setBackground(Ui.round(this, j == k ? Ui.BLUE : Look.card(), 16)); }
                pick.accept(k);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(8);
            l.addView(tv[i], lp);
        }
        sv.addView(l);
        return sv;
    }

    private View row(String label, View v) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(0, dp(8), 0, dp(2));
        r.addView(Ui.text(this, label, 12, 0xFF999999, Gravity.START));
        r.addView(v);
        return r;
    }

    private void settingsDialog() {
        showBars(false);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(20), 0, dp(20), 0);
        ScrollView sv = new ScrollView(this);
        sv.addView(l);
        l.addView(row("Color de fondo", chips(BG_NAMES, bgChoice(), i -> { ReadPrefs.p(this).edit().putInt("pgBg", i).apply(); paint(); })));
        Switch inv = new Switch(this);
        inv.setText("Modo noche (invertir colores)");
        inv.setTextColor(Look.text());
        inv.setChecked(invert());
        inv.setOnCheckedChangeListener((b, v) -> { ReadPrefs.p(this).edit().putBoolean("pgInvert", v).apply(); paint(); });
        l.addView(inv);
        if (!pdf) {
            Switch rt = new Switch(this);
            rt.setText("Leer de derecha a izquierda (manga)");
            rt.setTextColor(Look.text());
            rt.setChecked(rtl());
            rt.setOnCheckedChangeListener((b, v) -> ReadPrefs.p(this).edit().putBoolean("rtl_" + rec.id, v).apply());
            l.addView(rt);
        }
        l.addView(row("Animación al pasar página", chips(ReadPrefs.ANIMS, ReadPrefs.anim(this), i -> ReadPrefs.p(this).edit().putInt("anim", i).apply())));
        l.addView(row("Orientación", chips(new String[]{"Automática", "Vertical", "Horizontal"}, ReadPrefs.orient(this), i -> { ReadPrefs.p(this).edit().putInt("orient", i).apply(); applyWindow(); })));
        l.addView(row("Velocidad del avance automático", chips(ReadPrefs.SPEED_NAMES, ReadPrefs.speed(this), i -> ReadPrefs.p(this).edit().putInt("speed", i).apply())));
        int br = ReadPrefs.brightness(this);
        Switch sys = new Switch(this);
        sys.setText("Brillo del sistema");
        sys.setTextColor(Look.text());
        sys.setChecked(br < 0);
        sys.setOnCheckedChangeListener((b, v) -> { ReadPrefs.p(this).edit().putInt("brightness", v ? -1 : 60).apply(); applyWindow(); });
        l.addView(sys);
        SeekBar bs = new SeekBar(this);
        bs.setMax(98);
        bs.setProgress((br < 0 ? 60 : br) - 2);
        bs.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) { }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { ReadPrefs.p(PageReaderActivity.this).edit().putInt("brightness", s.getProgress() + 2).apply(); applyWindow(); }
        });
        l.addView(row("Brillo de la lectura", bs));
        Switch vol = new Switch(this);
        vol.setText("Pasar página con las teclas de volumen");
        vol.setTextColor(Look.text());
        vol.setChecked(ReadPrefs.volumeKeys(this));
        vol.setOnCheckedChangeListener((b, v) -> ReadPrefs.p(this).edit().putBoolean("volkeys", v).apply());
        l.addView(vol);
        l.addView(Ui.text(this, "Zoom: pellizca o toca dos veces la página. Con zoom, arrastra para moverte.", 12, 0xFF999999, Gravity.START));
        new Dlg(this).setTitle("Ajustes de lectura").setView(sv).setPositiveButton("Listo", null).show();
    }
}
