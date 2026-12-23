package com.duck.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.*;
import android.graphics.pdf.PdfDocument;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintDocumentInfo;
import android.print.PrintManager;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.*;

import java.io.*;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Document reader: opens PDFs (view, annotate, rearrange pages, save, print) and plain text files (edit, find, replace, save). */
public class DocsActivity extends Activity {
    private static final int GREY = 0xFF999999, OPEN_CODE = 21;
    private static final String[] TEXT_EXT = {"txt", "md", "csv", "json", "xml", "html", "htm", "log", "ini", "conf", "yml", "yaml", "srt", "java", "py", "js", "css", "kt"};

    private static final class Ann {
        int type; // 0 pen, 1 highlighter, 2 text
        int color;
        float width; // fraction of page width
        final ArrayList<float[]> pts = new ArrayList<>();
        String text = "";
        float x, y;
    }

    private SharedPreferences prefs;
    private FrameLayout root;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();

    // current document
    private File doc;          // file being read (original or cached copy)
    private File origin;       // original file we may save over (null when it came from another app)
    private String docName = "";

    // pdf
    private PdfRenderer renderer;
    private ParcelFileDescriptor pfd;
    private final List<Integer> order = new ArrayList<>();
    private final Map<Integer, Integer> rot = new HashMap<>();
    private final Map<Integer, List<Ann>> anns = new HashMap<>();
    private final ArrayList<Runnable> undo = new ArrayList<>();
    private int pos;
    private boolean night, annotating, edited;
    private int tool; // 0 pen 1 highlighter 2 text 3 eraser
    private int color = 0xFFE53935;
    private ZoomImageView zoom;
    private Canvas2 canvasView;
    private TextView pageLabel;
    private LinearLayout toolbar;
    private final LruCache<String, Bitmap> pages = new LruCache<String, Bitmap>(64 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    private int renderToken;

    // text
    private EditText editor;
    private boolean dirty;
    private float textSize = 16;
    private final ArrayList<String> hist = new ArrayList<>();
    private final ArrayList<Integer> histCur = new ArrayList<>();
    private int hpos;
    private boolean silent;
    private long lastEdit;

    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        prefs = getSharedPreferences("docs", MODE_PRIVATE);
        root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        setContentView(root);
        Intent in = getIntent();
        if (in != null && in.getData() != null && Intent.ACTION_VIEW.equals(in.getAction())) openUri(in.getData(), in.getType());
        else if (in != null && in.getStringExtra("path") != null) openFile(new File(in.getStringExtra("path")));
        else home();
    }

    @Override protected void onNewIntent(Intent in) {
        super.onNewIntent(in);
        if (in != null && in.getData() != null) openUri(in.getData(), in.getType());
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        closePdf();
        pool.shutdownNow();
    }

    // ================= Home =================

    private int homeFilter; // 0 all, 1 PDF, 2 text, 3 recent
    private String homeQuery = "";
    private final List<File> everything = new ArrayList<>();
    private final List<File> recentList = new ArrayList<>();
    private final List<File> homeShown = new ArrayList<>();
    private BaseAdapter homeAdapter;
    private TextView homeMsg;
    private FrameLayout homeDrawer;
    private boolean scanned;

    private void home() {
        closePdf();
        editor = null;
        homeDrawer = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root.setBackgroundColor(Look.background());
        root.removeAllViews();
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        root.addView(page, -1, -1);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(20), dp(8), 0);
        top.addView(Ui.icon(this, R.drawable.ic_menu, this::openHomeDrawer), dp(48), dp(48));
        TextView t = Ui.text(this, "Documentos", 24, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(8), 0, dp(6), 0);
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(Ui.icon(this, R.drawable.ic_add, this::newText), dp(48), dp(48));
        top.addView(Ui.icon(this, R.drawable.ic_close, this::finish), dp(48), dp(48));
        page.addView(top, -1, dp(76));

        EditText search = new EditText(this);
        search.setHint("Buscar documento");
        search.setSingleLine();
        search.setTextColor(Look.text());
        search.setHintTextColor(GREY);
        search.setTextSize(15);
        search.setText(homeQuery);
        search.setBackground(Ui.round(this, Look.card(), 24));
        search.setPadding(dp(18), 0, dp(18), 0);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence x, int a, int b, int c) { }
            public void onTextChanged(CharSequence x, int a, int b, int c) { homeQuery = x.toString().trim().toLowerCase(Locale.ROOT); refilter(); }
            public void afterTextChanged(Editable e) { }
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, dp(46));
        sp.setMargins(dp(16), dp(4), dp(16), dp(8));
        page.addView(search, sp);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(this);
        chips.setPadding(dp(12), 0, dp(12), dp(8));
        hs.addView(chips);
        String[] names = {"Todos", "PDF", "Texto", "Recientes"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView c = Ui.text(this, names[i], 14, homeFilter == i ? Color.WHITE : Look.text(), Gravity.CENTER);
            c.setBackground(Ui.round(this, homeFilter == i ? Ui.BLUE : Look.card(), 18));
            c.setPadding(dp(16), dp(8), dp(16), dp(8));
            c.setOnClickListener(v -> { homeFilter = idx; home(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(8);
            chips.addView(c, lp);
        }
        page.addView(hs, -1, -2);

        homeMsg = Ui.text(this, "", 15, GREY, Gravity.CENTER);
        homeMsg.setPadding(dp(40), dp(40), dp(40), 0);
        page.addView(homeMsg, -1, -2);
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(0, dp(2), 0, dp(24));
        homeAdapter = new BaseAdapter() {
            public int getCount() { return homeShown.size(); }
            public Object getItem(int i) { return homeShown.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup p) { return docRow(homeShown.get(i)); }
        };
        list.setAdapter(homeAdapter);
        list.setOnItemClickListener((p, v, i, id) -> openFile(homeShown.get(i)));
        page.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        if (scanned) { refilter(); return; }
        homeMsg.setText("Buscando documentos…");
        new Thread(() -> {
            List<File> scan = new ArrayList<>();
            walk(Util.ROOT, scan, 0);
            Collections.sort(scan, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
            ui.post(() -> { everything.clear(); everything.addAll(scan); scanned = true; if (homeMsg != null) refilter(); });
        }).start();
    }

    private void refilter() {
        recentList.clear();
        for (String r : prefs.getString("recent", "").split("\n")) if (!r.isEmpty() && new File(r).isFile()) recentList.add(new File(r));
        homeShown.clear();
        List<File> src = homeFilter == 3 ? recentList : everything;
        for (File f : src) {
            boolean pdf = isPdfName(f.getName());
            if (homeFilter == 1 && !pdf) continue;
            if (homeFilter == 2 && pdf) continue;
            if (!homeQuery.isEmpty() && !f.getName().toLowerCase(Locale.ROOT).contains(homeQuery)) continue;
            homeShown.add(f);
        }
        homeMsg.setText(!scanned && homeFilter != 3 ? "Buscando documentos…" : homeShown.isEmpty()
                ? (homeFilter == 3 ? "Todavía no has abierto documentos." : "No se encontraron documentos.\nUsa «Abrir archivo» o crea un texto nuevo.") : "");
        homeMsg.setVisibility(homeMsg.getText().length() == 0 ? View.GONE : View.VISIBLE);
        homeAdapter.notifyDataSetChanged();
    }

    private View docRow(File f) {
        boolean pdf = isPdfName(f.getName());
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(12), dp(10), dp(10), dp(10));
        r.setBackground(Ui.round(this, Look.card(), 22));
        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(Ui.round(this, pdf ? 0xFFE5534B : 0xFF2BB3A3, 16));
        ImageView ic = new ImageView(this);
        ic.setImageResource(pdf ? R.drawable.ic_doc : R.drawable.ic_note);
        ic.setColorFilter(Color.WHITE);
        ic.setPadding(dp(13), dp(9), dp(13), dp(17));
        badge.addView(ic, -1, -1);
        TextView tag = Ui.text(this, pdf ? "PDF" : ext(f).toUpperCase(Locale.ROOT), 9, Color.WHITE, Gravity.CENTER);
        tag.setTypeface(Typeface.DEFAULT_BOLD);
        tag.setSingleLine();
        badge.addView(tag, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        tag.setPadding(0, 0, 0, dp(5));
        r.addView(badge, dp(50), dp(54));
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setPadding(dp(14), 0, 0, 0);
        TextView t = Ui.text(this, f.getName(), 16, Look.text(), Gravity.START);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        w.addView(t);
        TextView s = Ui.text(this, size(f.length()) + "  ·  " + new java.text.SimpleDateFormat("d MMM yyyy", new Locale("es")).format(new Date(f.lastModified()))
                + "  ·  " + (f.getParentFile() == null ? "" : f.getParentFile().getName()), 12, GREY, Gravity.START);
        s.setMaxLines(1);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        w.addView(s);
        r.addView(w, new LinearLayout.LayoutParams(0, -2, 1));
        FrameLayout cell = new FrameLayout(this);
        cell.setPadding(dp(12), dp(3), dp(12), dp(3));
        cell.addView(r, -1, -2);
        return cell;
    }

    private static String ext(File f) {
        String n = f.getName();
        int d = n.lastIndexOf('.');
        return d < 0 ? "TXT" : n.substring(d + 1);
    }

    private void openHomeDrawer() {
        if (homeDrawer != null) return;
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0x88000000);
        overlay.setOnClickListener(v -> closeHomeDrawer());
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Look.dialog());
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(0, dp(24), 0, dp(24));
        TextView head = Ui.text(this, "Documentos", 24, Ui.BLUE, Gravity.START);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setPadding(dp(24), dp(12), dp(24), dp(16));
        p.addView(head);
        p.addView(drawerEntry(R.drawable.ic_doc, "Todos los documentos", homeFilter == 0, () -> { homeFilter = 0; home(); }));
        p.addView(drawerEntry(R.drawable.ic_pages, "PDF", homeFilter == 1, () -> { homeFilter = 1; home(); }));
        p.addView(drawerEntry(R.drawable.ic_note, "Textos", homeFilter == 2, () -> { homeFilter = 2; home(); }));
        p.addView(drawerEntry(R.drawable.ic_recent, "Recientes", homeFilter == 3, () -> { homeFilter = 3; home(); }));
        p.addView(drawerSection("Crear y abrir"));
        p.addView(drawerEntry(R.drawable.ic_folder, "Abrir archivo", false, () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/pdf", "text/*", "application/json", "application/xml"});
            startActivityForResult(i, OPEN_CODE);
        }));
        p.addView(drawerEntry(R.drawable.ic_add, "Nuevo texto", false, this::newText));
        p.addView(drawerSection(""));
        p.addView(drawerEntry(R.drawable.ic_restore, "Buscar de nuevo", false, () -> { scanned = false; everything.clear(); home(); }));
        p.addView(drawerEntry(R.drawable.ic_night, "Modo noche en PDF", false, () -> {
            boolean on = !prefs.getBoolean("night", false);
            prefs.edit().putBoolean("night", on).apply();
            Util.toast(this, on ? "Los PDF se abrirán en modo noche" : "Los PDF se abrirán en modo claro");
        }));
        p.addView(drawerEntry(R.drawable.ic_info, "Acerca de", false, () -> new Dlg(this).setTitle("Documentos")
                .setMessage("Lector de PDF y textos de Archivitos. Las anotaciones se guardan en una copia nueva; el original no se toca.")
                .setPositiveButton("Cerrar", null).show()));
        sv.addView(p, -1, -2);
        overlay.addView(sv, new FrameLayout.LayoutParams(dp(290), -1, Gravity.START));
        homeDrawer = overlay;
        root.addView(overlay, -1, -1);
    }

    private void closeHomeDrawer() {
        if (homeDrawer == null) return;
        root.removeView(homeDrawer);
        homeDrawer = null;
    }

    private View drawerSection(String s) {
        TextView t = Ui.text(this, s, 13, GREY, Gravity.START);
        t.setPadding(dp(24), dp(16), dp(24), dp(4));
        return t;
    }

    private View drawerEntry(int icon, String name, boolean on, Runnable run) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(dp(24), 0, dp(16), 0);
        if (on) l.setBackground(Ui.round(this, Look.active(), 28));
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(Look.text());
        l.addView(i, dp(22), dp(22));
        TextView t = Ui.text(this, name, 16, Look.text(), Gravity.START);
        t.setPadding(dp(20), 0, 0, 0);
        l.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        l.setOnClickListener(v -> { closeHomeDrawer(); run.run(); });
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(8), dp(2), dp(8), dp(2));
        f.addView(l, -1, dp(52));
        return f;
    }

    private void walk(File dir, List<File> out, int depth) {
        File[] fs = dir.listFiles();
        if (fs == null || depth > 6 || out.size() > 3000) return;
        for (File f : fs) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) { if (!n.equals("Android") && !n.equals("DuckGallery") && !n.equals("MIUI") && !n.toLowerCase(Locale.ROOT).contains("battery") && !n.toLowerCase(Locale.ROOT).contains("cache") && !n.toLowerCase(Locale.ROOT).contains("log")) walk(f, out, depth + 1); }
            else if (isDoc(n)) out.add(f);
        }
    }

    private static boolean isDoc(String n) {
        n = n.toLowerCase(Locale.ROOT);
        int d = n.lastIndexOf('.');
        if (d < 0) return false;
        String e = n.substring(d + 1);
        if (e.equals("pdf")) return true;
        for (String t : new String[]{"txt", "md", "csv", "json", "log", "srt"}) if (t.equals(e)) return true;
        return false;
    }

    private static boolean isPdfName(String n) { return n.toLowerCase(Locale.ROOT).endsWith(".pdf"); }

    private static String size(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return (b / 1024) + " KB";
        return String.format(Locale.US, "%.1f MB", b / 1048576f);
    }

    @Override protected void onActivityResult(int code, int res, Intent data) {
        if (code == OPEN_CODE && res == RESULT_OK && data != null && data.getData() != null) openUri(data.getData(), data.getType());
    }

    private View header(String title, Runnable back, Integer icon, Runnable action) {
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(20), dp(8), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, back), dp(48), dp(48));
        TextView t = Ui.text(this, title, 22, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        t.setPadding(dp(6), 0, dp(6), 0);
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        if (icon != null) top.addView(Ui.icon(this, icon, action), dp(48), dp(48));
        return top;
    }

    private TextView pill(String text, boolean primary) {
        TextView t = Ui.text(this, text, 15, primary ? Color.WHITE : Look.text(), Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setBackground(Ui.round(this, primary ? Ui.BLUE : Look.card(), 23));
        return t;
    }

    // ================= Opening =================

    private void openUri(Uri u, String type) {
        if ("file".equals(u.getScheme()) && u.getPath() != null) { openFile(new File(u.getPath())); return; }
        String name = null;
        try (android.database.Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (RuntimeException ignored) { }
        if (name == null) name = u.getLastPathSegment() == null ? "documento" : u.getLastPathSegment();
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (type != null && type.contains("pdf") && !isPdfName(name)) name += ".pdf";
        final String fname = name;
        final File dest = new File(new File(getCacheDir(), "docs"), fname);
        dest.getParentFile().mkdirs();
        Util.toast(this, "Abriendo…");
        new Thread(() -> {
            try (InputStream in = getContentResolver().openInputStream(u); OutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                ui.post(() -> show(dest, null));
            } catch (Exception e) {
                ui.post(() -> Util.toast(this, "No se pudo abrir el archivo"));
            }
        }).start();
    }

    private void openFile(File f) {
        if (!f.isFile()) { Util.toast(this, "El archivo ya no existe"); return; }
        List<String> rec = new ArrayList<>(Arrays.asList(prefs.getString("recent", "").split("\n")));
        rec.remove(f.getPath());
        rec.add(0, f.getPath());
        while (rec.size() > 12) rec.remove(rec.size() - 1);
        rec.removeAll(Collections.singleton(""));
        prefs.edit().putString("recent", android.text.TextUtils.join("\n", rec)).apply();
        show(f, f);
    }

    private void show(File f, File orig) {
        doc = f;
        origin = orig;
        docName = f.getName();
        if (isPdfName(docName)) openPdf(); else openText();
    }

    // ================= PDF =================

    private void closePdf() {
        try { if (renderer != null) renderer.close(); } catch (Exception ignored) { }
        try { if (pfd != null) pfd.close(); } catch (Exception ignored) { }
        renderer = null;
        pfd = null;
        pages.evictAll();
        order.clear(); rot.clear(); anns.clear(); undo.clear();
        annotating = false; edited = false; pos = 0;
    }

    private void openPdf() {
        closePdf();
        try {
            pfd = ParcelFileDescriptor.open(doc, ParcelFileDescriptor.MODE_READ_ONLY);
            renderer = new PdfRenderer(pfd);
        } catch (Exception e) {
            closePdf();
            new Dlg(this).setMessage("No se pudo abrir este PDF. Puede estar protegido con contraseña o dañado.")
                    .setPositiveButton("Aceptar", null).show();
            return;
        }
        for (int i = 0; i < renderer.getPageCount(); i++) order.add(i);
        night = prefs.getBoolean("night", false);
        pos = Math.min(prefs.getInt("pos:" + doc.getPath(), 0), order.size() - 1);
        buildPdfUi();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        showPage();
    }

    private void buildPdfUi() {
        root.removeAllViews();
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        root.addView(page, -1, -1);
        LinearLayout top = (LinearLayout) header(docName, this::backFromPdf, R.drawable.ic_more, this::pdfMenu);
        pageLabel = Ui.text(this, "", 14, Look.text(), Gravity.CENTER);
        pageLabel.setBackground(Ui.round(this, Look.card(), 16));
        pageLabel.setPadding(dp(12), dp(6), dp(12), dp(6));
        pageLabel.setOnClickListener(v -> jumpDialog());
        top.addView(pageLabel, top.getChildCount() - 1, new LinearLayout.LayoutParams(-2, -2));
        page.addView(top, -1, dp(76));

        FrameLayout stage = new FrameLayout(this);
        page.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        zoom = new ZoomImageView(this, d -> go(pos + d));
        zoom.tap = () -> { };
        stage.addView(zoom, -1, -1);
        canvasView = new Canvas2(this);
        canvasView.setVisibility(View.GONE);
        stage.addView(canvasView, -1, -1);

        makeToolbar(page);
        drawToolbar();
        applyNight();
    }

    private void makeToolbar(LinearLayout page) {
        toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER);
        toolbar.setPadding(dp(6), dp(4), dp(6), dp(4));
        toolbar.setBackground(Ui.round(this, Look.bar(), 30));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(66));
        lp.setMargins(dp(12), dp(4), dp(12), dp(10));
        page.addView(toolbar, lp);
    }

    private void drawToolbar() {
        toolbar.removeAllViews();
        if (!annotating) {
            bar(R.drawable.ic_title, "Escribir", () -> { tool = 2; setAnnotating(true); });
            bar(R.drawable.ic_edit, "Dibujar", () -> { tool = 0; setAnnotating(true); });
            bar(R.drawable.ic_pages, "Páginas", this::pagesMenu);
            bar(R.drawable.ic_night, night ? "Claro" : "Noche", () -> { night = !night; prefs.edit().putBoolean("night", night).apply(); applyNight(); drawToolbar(); });
            bar(R.drawable.ic_save, "Guardar", this::saveDialog);
        } else {
            bar(R.drawable.ic_edit, "Lápiz", () -> { tool = 0; drawToolbar(); }, tool == 0);
            bar(R.drawable.ic_highlighter, "Resaltar", () -> { tool = 1; drawToolbar(); }, tool == 1);
            bar(R.drawable.ic_title, "Texto", () -> { tool = 2; drawToolbar(); }, tool == 2);
            bar(R.drawable.ic_cut, "Borrador", () -> { tool = 3; drawToolbar(); }, tool == 3);
            bar(R.drawable.ic_palette, "Color", this::colorMenu);
            bar(R.drawable.ic_undo, "Deshacer", this::undoLast);
            bar(R.drawable.ic_check, "Listo", () -> setAnnotating(false));
        }
    }

    private void bar(int icon, String label, Runnable run) { bar(icon, label, run, false); }

    private void bar(int icon, String label, Runnable run, boolean on) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(on ? Color.WHITE : Look.text());
        i.setPadding(dp(6), dp(6), dp(6), dp(6));
        if (on) i.setBackground(Ui.round(this, Ui.BLUE, 14));
        l.addView(i, dp(34), dp(34));
        TextView t = Ui.text(this, label, 10, on ? Ui.BLUE : GREY, Gravity.CENTER);
        t.setSingleLine(true);
        l.addView(t);
        l.setOnClickListener(v -> run.run());
        toolbar.addView(l, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private void applyNight() {
        ColorMatrix inv = new ColorMatrix(new float[]{-1, 0, 0, 0, 255, 0, -1, 0, 0, 255, 0, 0, -1, 0, 255, 0, 0, 0, 1, 0});
        ColorMatrixColorFilter f = night ? new ColorMatrixColorFilter(inv) : null;
        zoom.setColorFilter(f);
        canvasView.filter = f;
        canvasView.invalidate();
        root.setBackgroundColor(night ? 0xFF000000 : Look.background());
    }

    private void pdfMenu() {
        new Ui.Menu(this).title(docName)
                .add("Ir a una página", R.drawable.ic_pages, this::jumpDialog)
                .add("Guardar una copia", R.drawable.ic_save, this::saveDialog)
                .add("Imprimir", R.drawable.ic_print, () -> exportThen(this::print))
                .add("Esta página como imagen", R.drawable.ic_photos, this::pageAsImage)
                .add("Enviar", R.drawable.ic_send, () -> exportThen(this::sharePdf))
                .add("Información", R.drawable.ic_info, () -> new Dlg(this).setTitle(docName)
                        .setMessage(order.size() + " páginas\n" + size(doc.length()) + "\n\n" + doc.getPath()
                                + "\n\nAl guardar puedes elegir entre reemplazar el original o hacer una copia nueva.")
                        .setPositiveButton("Cerrar", null).show())
                .show();
    }

    private void go(int p) {
        if (p < 0 || p >= order.size() || annotating) return;
        pos = p;
        showPage();
    }

    private void jumpDialog() {
        Util.ask(this, "Ir a la página (1-" + order.size() + ")", null, "Número", "Ir", String.valueOf(pos + 1), s -> {
            try { go(Integer.parseInt(s.trim()) - 1); } catch (NumberFormatException e) { Util.toast(this, "Escribe un número"); }
        });
    }

    private String key(int idx, int w) { return idx + ":" + rot(idx) + ":" + w; }

    private int rot(int idx) { Integer r = rot.get(idx); return r == null ? 0 : r; }

    private int renderWidth() { return Math.min(1500, Math.max(720, getResources().getDisplayMetrics().widthPixels * 2)); }

    private void showPage() {
        if (renderer == null || order.isEmpty()) return;
        pageLabel.setText((pos + 1) + " / " + order.size());
        prefs.edit().putInt("pos:" + doc.getPath(), pos).apply();
        final int idx = order.get(pos), w = renderWidth(), token = ++renderToken;
        Bitmap hit = pages.get(key(idx, w));
        if (hit != null) { present(hit, idx); prefetch(pos + 1, w); return; }
        pool.execute(() -> {
            Bitmap b = render(idx, w);
            ui.post(() -> { if (token == renderToken && b != null) present(b, idx); });
            if (b != null) {
                final int nxt = pos + 1;
                ui.post(() -> prefetch(nxt, w));
            }
        });
    }

    private void prefetch(int p, int w) {
        if (p < 0 || p >= order.size()) return;
        final int idx = order.get(p);
        if (pages.get(key(idx, w)) != null) return;
        pool.execute(() -> render(idx, w));
    }

    private Bitmap render(int idx, int w) {
        String k = key(idx, w);
        Bitmap have = pages.get(k);
        if (have != null) return have;
        try {
            PdfRenderer r = renderer;
            if (r == null) return null;
            PdfRenderer.Page p;
            synchronized (r) { p = r.openPage(idx); }
            Bitmap bmp;
            try {
                int h = Math.max(1, Math.round(w * (float) p.getHeight() / p.getWidth()));
                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                bmp.eraseColor(Color.WHITE);
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            } finally { p.close(); }
            int deg = rot(idx);
            if (deg != 0) {
                Matrix m = new Matrix();
                m.postRotate(deg);
                Bitmap t = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                bmp.recycle();
                bmp = t;
            }
            pages.put(k, bmp);
            return bmp;
        } catch (Throwable e) {
            return null;
        }
    }

    private void present(Bitmap plain, int idx) {
        current = plain;
        List<Ann> list = anns.get(idx);
        if (annotating) { canvasView.setPage(plain, list == null ? new ArrayList<>() : list); return; }
        if (list == null || list.isEmpty()) { zoom.setImageBitmap(plain); return; }
        Bitmap c = plain.copy(Bitmap.Config.ARGB_8888, true);
        drawAnns(new Canvas(c), c.getWidth(), c.getHeight(), list);
        zoom.setImageBitmap(c);
    }

    private Bitmap current;

    private void setAnnotating(boolean on) {
        annotating = on;
        canvasView.setVisibility(on ? View.VISIBLE : View.GONE);
        zoom.setVisibility(on ? View.GONE : View.VISIBLE);
        drawToolbar();
        if (on) Util.toast(this, tool == 2 ? "Toca la página para escribir. Toca un texto para editarlo o arrástralo para moverlo." : "Dibuja sobre la página. El zoom se activa al terminar.");
        showPage();
    }

    private List<Ann> annsOf(int idx) {
        List<Ann> l = anns.get(idx);
        if (l == null) { l = new ArrayList<>(); anns.put(idx, l); }
        return l;
    }

    private void undoLast() {
        if (undo.isEmpty()) { Util.toast(this, "No hay nada que deshacer"); return; }
        undo.remove(undo.size() - 1).run();
        showPage();
    }

    private void colorMenu() {
        int[] cols = {0xFFE53935, 0xFF1E88E5, 0xFF43A047, 0xFFFDD835, 0xFFFB8C00, 0xFF8E24AA, 0xFF000000, 0xFFFFFFFF};
        String[] names = {"Rojo", "Azul", "Verde", "Amarillo", "Naranja", "Morado", "Negro", "Blanco"};
        Ui.Menu m = new Ui.Menu(this).title("Color");
        for (int i = 0; i < cols.length; i++) {
            final int c = cols[i];
            m.add(names[i], R.drawable.ic_palette, color == c, () -> { color = c; Util.toast(this, "Color elegido"); });
        }
        m.show();
    }

    private static void drawAnns(Canvas c, int W, int H, List<Ann> list) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (Ann a : list) drawAnn(c, W, H, a, p);
    }

    private static void drawAnn(Canvas c, int W, int H, Ann a, Paint p) {
        p.reset();
        p.setAntiAlias(true);
        if (a.type == 2) {
            p.setColor(a.color);
            p.setTextSize(a.width * W);
            String[] lines = a.text.split("\n");
            for (int i = 0; i < lines.length; i++) c.drawText(lines[i], a.x * W, a.y * H + i * a.width * W * 1.2f, p);
            return;
        }
        if (a.pts.isEmpty()) return;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeCap(a.type == 1 ? Paint.Cap.BUTT : Paint.Cap.ROUND);
        p.setStrokeWidth(a.width * W);
        p.setColor(a.color);
        if (a.type == 1) p.setAlpha(95);
        Path path = new Path();
        float[] f = a.pts.get(0);
        path.moveTo(f[0] * W, f[1] * H);
        if (a.pts.size() == 1) path.lineTo(f[0] * W + 0.1f, f[1] * H);
        for (int i = 1; i < a.pts.size(); i++) path.lineTo(a.pts.get(i)[0] * W, a.pts.get(i)[1] * H);
        c.drawPath(path, p);
    }

    /** The page as the person draws on it. Touch coordinates become fractions of the page so they survive any size. */
    private final class Canvas2 extends View {
        Bitmap bmp;
        List<Ann> list = new ArrayList<>();
        Ann live, drag;
        float offX, offY, oldX, oldY;
        boolean moved;
        final RectF rect = new RectF();
        ColorFilter filter;
        final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

        Canvas2(Activity a) { super(a); }

        void setPage(Bitmap b, List<Ann> l) { bmp = b; list = l; requestLayout(); invalidate(); }

        void fitRect() {
            if (bmp == null) return;
            float s = Math.min(getWidth() / (float) bmp.getWidth(), getHeight() / (float) bmp.getHeight());
            float w = bmp.getWidth() * s, h = bmp.getHeight() * s;
            rect.set((getWidth() - w) / 2, (getHeight() - h) / 2, (getWidth() + w) / 2, (getHeight() + h) / 2);
        }

        @Override protected void onDraw(Canvas c) {
            if (bmp == null) return;
            fitRect();
            paint.setColorFilter(filter);
            c.drawBitmap(bmp, null, rect, paint);
            c.save();
            c.translate(rect.left, rect.top);
            int W = (int) rect.width(), H = (int) rect.height();
            Paint p = new Paint();
            for (Ann a : list) drawAnn(c, W, H, a, p);
            if (live != null) drawAnn(c, W, H, live, p);
            c.restore();
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (bmp == null || !annotating) return false;
            fitRect();
            float nx = (e.getX() - rect.left) / rect.width(), ny = (e.getY() - rect.top) / rect.height();
            nx = Math.max(0, Math.min(1, nx));
            ny = Math.max(0, Math.min(1, ny));
            final int idx = order.get(pos);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    if (tool == 2) {
                        drag = hitText(nx, ny, idx);
                        if (drag == null) { askText(nx, ny, idx); return true; }
                        offX = nx - drag.x; offY = ny - drag.y; oldX = drag.x; oldY = drag.y; moved = false;
                        return true;
                    }
                    if (tool == 3) { erase(nx, ny, idx); return true; }
                    live = new Ann();
                    live.type = tool;
                    live.color = color;
                    live.width = tool == 1 ? 0.028f : 0.006f;
                    live.pts.add(new float[]{nx, ny});
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (drag != null) {
                        if (Math.abs(drag.x - (nx - offX)) + Math.abs(drag.y - (ny - offY)) > 0.004f || moved) {
                            moved = true;
                            drag.x = nx - offX;
                            drag.y = ny - offY;
                            invalidate();
                        }
                    } else if (live != null) { live.pts.add(new float[]{nx, ny}); invalidate(); }
                    else if (tool == 3) erase(nx, ny, idx);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (drag != null) {
                        final Ann d = drag;
                        drag = null;
                        if (moved) {
                            final float ox = oldX, oy = oldY;
                            edited = true;
                            undo.add(() -> { d.x = ox; d.y = oy; });
                            invalidate();
                        } else editText(d);
                        return true;
                    }
                    if (live != null) {
                        final Ann done = live;
                        live = null;
                        final List<Ann> l = annsOf(idx);
                        l.add(done);
                        edited = true;
                        undo.add(() -> l.remove(done));
                        invalidate();
                    }
                    return true;
            }
            return true;
        }

        void askText(float nx, float ny, int idx) {
            textDialog(null, a -> {
                a.x = nx;
                a.y = ny;
                List<Ann> l = annsOf(idx);
                l.add(a);
                edited = true;
                undo.add(() -> l.remove(a));
                invalidate();
            }, null);
        }

        void editText(Ann a) {
            final int idx = order.get(pos);
            textDialog(a, done -> {
                edited = true;
                invalidate();
            }, () -> {
                final List<Ann> l = annsOf(idx);
                final int at = l.indexOf(a);
                l.remove(a);
                undo.add(() -> l.add(Math.min(Math.max(at, 0), l.size()), a));
                edited = true;
                invalidate();
            });
        }

        /** Text that was already written on the page (tap to edit, drag to move). */
        Ann hitText(float nx, float ny, int idx) {
            List<Ann> l = annsOf(idx);
            fitRect();
            float W = rect.width(), H = rect.height();
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            for (int i = l.size() - 1; i >= 0; i--) {
                Ann a = l.get(i);
                if (a.type != 2) continue;
                p.setTextSize(a.width * W);
                String[] lines = a.text.split("\n");
                float w = 0;
                for (String ln : lines) w = Math.max(w, p.measureText(ln));
                float sz = a.width * W;
                float left = a.x * W - sz * 0.3f, right = a.x * W + w + sz * 0.3f;
                float top = a.y * H - sz * 1.1f, bottom = a.y * H + (lines.length - 1) * sz * 1.2f + sz * 0.45f;
                float tx = nx * W, ty = ny * H;
                if (tx >= left && tx <= right && ty >= top && ty <= bottom) return a;
            }
            return null;
        }

        void erase(float nx, float ny, int idx) {
            List<Ann> l = annsOf(idx);
            for (int i = l.size() - 1; i >= 0; i--) {
                Ann a = l.get(i);
                boolean hit = false;
                if (a.type == 2) hit = Math.abs(a.x + 0.1f - nx) < 0.12f && ny > a.y - 0.04f && ny < a.y + 0.03f * a.text.split("\n").length + 0.02f;
                else for (float[] pt : a.pts) if (Math.hypot(pt[0] - nx, (pt[1] - ny) * 1.3f) < 0.03f) { hit = true; break; }
                if (hit) {
                    final int at = i;
                    l.remove(i);
                    undo.add(() -> l.add(Math.min(at, l.size()), a));
                    edited = true;
                    invalidate();
                    return;
                }
            }
        }
    }

    /** Write or edit a text on the page: the words, the size and (when it already exists) delete. */
    private void textDialog(Ann existing, java.util.function.Consumer<Ann> ok, Runnable delete) {
        final float[] sizes = {0.022f, 0.032f, 0.048f};
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(8), dp(22), 0);
        final EditText e = new EditText(this);
        e.setHint("Escribe aquí");
        e.setMinLines(2);
        e.setGravity(Gravity.TOP);
        e.setTextColor(Look.text());
        e.setHintTextColor(GREY);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        if (existing != null) e.setText(existing.text);
        box.addView(e, -1, -2);
        final RadioGroup g = new RadioGroup(this);
        g.setOrientation(RadioGroup.HORIZONTAL);
        String[] names = {"Pequeña", "Mediana", "Grande"};
        int cur = 1;
        if (existing != null) for (int i = 0; i < 3; i++) if (Math.abs(existing.width - sizes[i]) < 0.002f) cur = i;
        if (existing != null && Math.abs(existing.width - sizes[cur]) >= 0.002f) cur = existing.width < 0.027f ? 0 : existing.width < 0.04f ? 1 : 2;
        for (int i = 0; i < 3; i++) {
            RadioButton r = new RadioButton(this);
            r.setText(names[i]);
            r.setTextColor(Look.text());
            r.setId(100 + i);
            g.addView(r);
        }
        g.check(100 + cur);
        box.addView(g);
        Dlg d = new Dlg(this).setTitle(existing == null ? "Escribir en la página" : "Editar texto").setView(box)
                .setPositiveButton("HECHO", (x, w) -> {
                    String t = e.getText().toString();
                    if (t.trim().isEmpty()) { if (existing != null && delete != null) delete.run(); return; }
                    float sz = sizes[Math.max(0, Math.min(2, g.getCheckedRadioButtonId() - 100))];
                    if (existing == null) {
                        Ann a = new Ann();
                        a.type = 2;
                        a.color = color;
                        a.width = sz;
                        a.text = t;
                        ok.accept(a);
                    } else {
                        final String ot = existing.text;
                        final float ow = existing.width;
                        existing.text = t;
                        existing.width = sz;
                        undo.add(() -> { existing.text = ot; existing.width = ow; });
                        ok.accept(existing);
                    }
                });
        if (existing != null) d.setNeutralButton("ELIMINAR", (x, w) -> { if (delete != null) delete.run(); });
        d.setNegativeButton("CANCELAR", null).show();
    }

    // ---- Pages ----

    private void pagesMenu() {
        final int idx = order.get(pos);
        new Ui.Menu(this).title("Página " + (pos + 1))
                .add("Girar a la derecha", R.drawable.ic_rotate, () -> rotatePage(idx, 90))
                .add("Girar a la izquierda", R.drawable.ic_rotate, () -> rotatePage(idx, 270))
                .add("Mover al inicio", R.drawable.ic_move, () -> movePage(0))
                .add("Mover al final", R.drawable.ic_move, () -> movePage(order.size() - 1))
                .add("Mover a la posición…", R.drawable.ic_move, () -> Util.ask(this, "Mover a la posición", null, "1-" + order.size(), "Mover", "", s -> {
                    try { movePage(Integer.parseInt(s.trim()) - 1); } catch (NumberFormatException e) { Util.toast(this, "Escribe un número"); }
                }))
                .line()
                .add("Quitar esta página", R.drawable.ic_trash, () -> {
                    if (order.size() < 2) { Util.toast(this, "El documento necesita al menos una página"); return; }
                    Util.confirm(this, "¿Quitar la página " + (pos + 1) + " del documento nuevo? El original no cambia.", () -> {
                        order.remove(pos);
                        edited = true;
                        pos = Math.min(pos, order.size() - 1);
                        showPage();
                    });
                })
                .show();
    }

    private void rotatePage(int idx, int deg) {
        rot.put(idx, (rot(idx) + deg) % 360);
        List<Ann> l = anns.get(idx);
        if (l != null) for (Ann a : l) {
            for (int s = 0; s < deg / 90; s++) {
                for (float[] p : a.pts) { float x = p[0]; p[0] = 1 - p[1]; p[1] = x; }
                float x = a.x; a.x = 1 - a.y; a.y = x;
            }
        }
        edited = true;
        showPage();
    }

    private void movePage(int to) {
        to = Math.max(0, Math.min(order.size() - 1, to));
        Integer v = order.remove(pos);
        order.add(to, v);
        pos = to;
        edited = true;
        showPage();
    }

    private void pageAsImage() {
        final Bitmap b = current;
        if (b == null) return;
        final int idx = order.get(pos);
        new Thread(() -> {
            try {
                Bitmap c = b.copy(Bitmap.Config.ARGB_8888, true);
                List<Ann> l = anns.get(idx);
                if (l != null) drawAnns(new Canvas(c), c.getWidth(), c.getHeight(), l);
                File dir = new File(Util.ROOT, "Pictures/Documentos");
                dir.mkdirs();
                String base = docName.replaceAll("\\.[^.]+$", "") + "_pag" + (pos + 1);
                File out = Util.unique(dir, base + ".png");
                try (FileOutputStream o = new FileOutputStream(out)) { c.compress(Bitmap.CompressFormat.PNG, 100, o); }
                Util.scan(this, out);
                ui.post(() -> Util.toast(this, "Guardada en Pictures/Documentos"));
            } catch (Exception e) { ui.post(() -> Util.toast(this, "No se pudo guardar la imagen")); }
        }).start();
    }

    // ---- Saving, sharing, printing ----

    private interface FileAction { void with(File f); }

    /** Builds the edited PDF (pages rendered with their notes) into a file. */
    private void buildPdf(File out) throws IOException {
        PdfDocument pd = new PdfDocument();
        try {
            int n = 0;
            for (int idx : order) {
                Bitmap b = render(idx, 1240);
                if (b == null) throw new IOException("No se pudo leer la página " + (n + 1));
                PdfDocument.Page pg = pd.startPage(new PdfDocument.PageInfo.Builder(b.getWidth(), b.getHeight(), ++n).create());
                Canvas c = pg.getCanvas();
                c.drawBitmap(b, 0, 0, null);
                List<Ann> l = anns.get(idx);
                if (l != null) drawAnns(c, b.getWidth(), b.getHeight(), l);
                pd.finishPage(pg);
            }
            try (FileOutputStream o = new FileOutputStream(out)) { pd.writeTo(o); }
        } finally { pd.close(); }
    }

    private void exportThen(FileAction next) {
        if (!edited) { next.with(doc); return; }
        final File tmp = new File(new File(getCacheDir(), "docs"), docName.replaceAll("\\.pdf$", "") + "_editado.pdf");
        tmp.getParentFile().mkdirs();
        Work.run(this, "Preparando PDF", p -> buildPdf(tmp), err -> {
            if (err != null) Util.toast(this, "No se pudo preparar: " + Work.message(err)); else next.with(tmp);
        });
    }

    private void saveDialog() {
        if (origin != null && origin.canWrite() && origin.getPath().startsWith(Util.ROOT.getPath())) {
            new Dlg(this).setTitle("Guardar").setMessage("Las páginas se guardan como imágenes: el texto escrito queda dibujado en la página, y el texto original del PDF ya no se podrá seleccionar.")
                    .setPositiveButton("SOBRE EL ORIGINAL", (d, w) -> saveOver())
                    .setNegativeButton("COPIA NUEVA", (d, w) -> saveCopy())
                    .setNeutralButton("CANCELAR", null).show();
        } else saveCopy();
    }

    private void saveOver() {
        final File tmp = new File(new File(getCacheDir(), "docs"), "guardando.pdf");
        tmp.getParentFile().mkdirs();
        final File target = origin;
        Work.run(this, "Guardando PDF", p -> buildPdf(tmp), err -> {
            if (err != null) { Util.toast(this, "No se pudo guardar: " + Work.message(err)); return; }
            closePdf();
            try (InputStream in = new FileInputStream(tmp); OutputStream out = new FileOutputStream(target)) {
                byte[] b = new byte[1 << 16];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
                Util.scan(this, target);
                Util.toast(this, "Guardado en " + target.getName());
            } catch (IOException e) {
                Util.toast(this, "No se pudo escribir sobre el original. Usa «Copia nueva».");
            }
            tmp.delete();
            show(target, target);
        });
    }

    private void saveCopy() {
        String base = docName.replaceAll("\\.pdf$", "");
        Util.ask(this, "Guardar como", "Se crea un PDF nuevo (las páginas se guardan como imágenes). El original no cambia.", "Nombre", "Guardar", base + (edited ? "_editado" : "_copia"), s -> {
            String n = s.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
            if (n.isEmpty()) return;
            if (!n.toLowerCase(Locale.ROOT).endsWith(".pdf")) n += ".pdf";
            File dir = new File(Util.ROOT, "Documents");
            dir.mkdirs();
            final File out = Util.unique(dir, n);
            Work.run(this, "Guardando PDF", p -> buildPdf(out), err -> {
                if (err != null) { Util.toast(this, "No se pudo guardar: " + Work.message(err)); return; }
                Util.scan(this, out);
                edited = false;
                Util.toast(this, "Guardado en Documents/" + out.getName());
            });
        });
    }

    private void sharePdf(File f) {
        Intent i = new Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uriFor(f))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, "Enviar PDF"));
    }

    /** ArchiveProvider only serves storage files; cached copies are copied somewhere it can reach first. */
    private Uri uriFor(File f) {
        if (f.getPath().startsWith(Util.ROOT.getPath())) return ArchiveProvider.uri(f);
        File dir = Shares.cleanDir(this);
        File c = new File(dir, f.getName());
        try (InputStream in = new FileInputStream(f); OutputStream out = new FileOutputStream(c)) {
            byte[] b = new byte[1 << 16];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        } catch (IOException ignored) { }
        return ArchiveProvider.uri(c);
    }

    private void print(final File f) {
        PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
        pm.print(docName, new PrintDocumentAdapter() {
            @Override public void onLayout(PrintAttributes o, PrintAttributes n, CancellationSignal c, LayoutResultCallback cb, Bundle x) {
                if (c.isCanceled()) { cb.onLayoutCancelled(); return; }
                cb.onLayoutFinished(new PrintDocumentInfo.Builder(docName).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), true);
            }

            @Override public void onWrite(PageRange[] r, ParcelFileDescriptor dest, CancellationSignal c, WriteResultCallback cb) {
                try (InputStream in = new FileInputStream(f); OutputStream out = new FileOutputStream(dest.getFileDescriptor())) {
                    byte[] b = new byte[1 << 16];
                    int n;
                    while ((n = in.read(b)) > 0) out.write(b, 0, n);
                    cb.onWriteFinished(new PageRange[]{PageRange.ALL_PAGES});
                } catch (IOException e) { cb.onWriteFailed(e.getMessage()); }
            }
        }, null);
    }

    private void backFromPdf() {
        if (annotating) { setAnnotating(false); return; }
        if (edited) {
            new Dlg(this).setMessage("Tienes cambios sin guardar en este documento.")
                    .setPositiveButton("Guardar", (d, w) -> saveDialog())
                    .setNegativeButton("Salir sin guardar", (d, w) -> home())
                    .setNeutralButton("Seguir", null).show();
        } else home();
    }

    // ================= Text =================

    private void newText() {
        doc = new File(new File(getCacheDir(), "docs"), "nuevo.txt");
        origin = null;
        docName = "Sin título.txt";
        buildTextUi("");
        dirty = false;
    }

    private void openText() {
        if (doc.length() > 8 * 1024 * 1024) { Util.toast(this, "El archivo es demasiado grande para editarlo"); return; }
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try (InputStream in = new FileInputStream(doc)) {
                byte[] b = new byte[1 << 16];
                int n;
                while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            }
            buildTextUi(new String(bo.toByteArray(), "UTF-8"));
            dirty = false;
        } catch (IOException e) { Util.toast(this, "No se pudo leer el archivo"); }
    }

    private void buildTextUi(String content) {
        closePdf();
        root.removeAllViews();
        root.setBackgroundColor(Look.background());
        textSize = prefs.getFloat("textSize", 16);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        root.addView(page, -1, -1);
        page.addView(header(docName, this::backFromText, R.drawable.ic_more, this::textMenu), -1, dp(76));
        editor = new EditText(this);
        editor.setBackground(null);
        editor.setHint("Escribe aquí…");
        editor.setHintTextColor(GREY);
        editor.setText(content);
        editor.setTextColor(Look.text());
        editor.setTextSize(textSize);
        editor.setLineSpacing(0, 1.15f);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setPadding(dp(20), dp(18), dp(20), dp(18));
        hist.clear();
        histCur.clear();
        hist.add(content);
        histCur.add(content.length());
        hpos = 0;
        final TextView counter = Ui.text(this, "", 12, GREY, Gravity.END);
        editor.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence x, int a, int b, int c) { }
            public void onTextChanged(CharSequence x, int a, int b, int c) {
                if (!silent) remember(x.toString(), editor.getSelectionEnd());
                dirty = true;
                String t = x.toString().trim();
                counter.setText((t.isEmpty() ? 0 : t.split("\\s+").length) + " palabras  ·  " + x.length() + " caracteres");
            }
            public void afterTextChanged(Editable e) { }
        });
        {
            String t = content.trim();
            counter.setText((t.isEmpty() ? 0 : t.split("\\s+").length) + " palabras  ·  " + content.length() + " caracteres");
        }
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(Ui.round(this, Look.card(), 26));
        sheet.addView(editor, new LinearLayout.LayoutParams(-1, 0, 1));
        counter.setPadding(dp(20), dp(4), dp(20), dp(12));
        sheet.addView(counter);
        LinearLayout.LayoutParams shl = new LinearLayout.LayoutParams(-1, 0, 1);
        shl.setMargins(dp(12), dp(4), dp(12), dp(8));
        page.addView(sheet, shl);
        makeToolbar(page);
        bar(R.drawable.ic_search, "Buscar", this::findDialog);
        bar(R.drawable.ic_undo, "Deshacer", () -> step(-1));
        bar(R.drawable.ic_redo, "Rehacer", () -> step(1));
        bar(R.drawable.ic_save, "Guardar", this::saveText);
        bar(R.drawable.ic_send, "Enviar", this::shareText);
    }

    /** Keeps the steps of the text so Deshacer and Rehacer work; fast typing counts as one step. */
    private void remember(String t, int cur) {
        while (hist.size() > hpos + 1) { hist.remove(hist.size() - 1); histCur.remove(histCur.size() - 1); }
        long now = System.currentTimeMillis();
        if (now - lastEdit < 700 && hpos > 0) { hist.set(hpos, t); histCur.set(hpos, cur); }
        else {
            hist.add(t);
            histCur.add(cur);
            hpos++;
            if (hist.size() > 200) { hist.remove(0); histCur.remove(0); hpos--; }
        }
        lastEdit = now;
    }

    private void step(int d) {
        int to = hpos + d;
        if (to < 0 || to >= hist.size()) { Util.toast(this, d < 0 ? "No hay nada que deshacer" : "No hay nada que rehacer"); return; }
        hpos = to;
        lastEdit = 0;
        silent = true;
        editor.setText(hist.get(hpos));
        editor.setSelection(Math.min(histCur.get(hpos), editor.length()));
        silent = false;
    }

    private void size(int d) {
        textSize = Math.max(10, Math.min(40, textSize + 2 * d));
        editor.setTextSize(textSize);
        prefs.edit().putFloat("textSize", textSize).apply();
    }

    private void textMenu() {
        new Ui.Menu(this).title(docName)
                .add("Guardar", R.drawable.ic_save, this::saveText)
                .add("Guardar como…", R.drawable.ic_save, this::saveTextAs)
                .add("Buscar y reemplazar", R.drawable.ic_search, this::findDialog)
                .add("Letra más grande", R.drawable.ic_zoom_in, () -> size(1))
                .add("Letra más pequeña", R.drawable.ic_zoom_out, () -> size(-1))
                .add("Conteo de palabras", R.drawable.ic_info, () -> {
                    String t = editor.getText().toString().trim();
                    int words = t.isEmpty() ? 0 : t.split("\\s+").length;
                    int lines = t.isEmpty() ? 0 : t.split("\n", -1).length;
                    new Dlg(this).setTitle("Conteo")
                            .setMessage(words + " palabras\n" + editor.getText().length() + " caracteres\n" + lines + " líneas").setPositiveButton("Cerrar", null).show();
                })
                .add("Enviar", R.drawable.ic_send, this::shareText)
                .show();
    }

    private void findDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(8), dp(22), 0);
        EditText find = new EditText(this), repl = new EditText(this);
        find.setHint("Buscar");
        repl.setHint("Reemplazar con");
        find.setSingleLine();
        repl.setSingleLine();
        box.addView(find);
        box.addView(repl);
        CheckBox cs = new CheckBox(this);
        cs.setText("Distinguir mayúsculas");
        box.addView(cs);
        AlertDialog d = new AlertDialog.Builder(this).setTitle("Buscar y reemplazar").setView(box)
                .setPositiveButton("Siguiente", null).setNegativeButton("Reemplazar todo", null).setNeutralButton("Cerrar", null).create();
        d.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String q = find.getText().toString();
            if (q.isEmpty()) return;
            String text = editor.getText().toString();
            int from = Math.max(editor.getSelectionEnd(), 0);
            int at = indexOf(text, q, from, cs.isChecked());
            if (at < 0) at = indexOf(text, q, 0, cs.isChecked());
            if (at < 0) { Util.toast(this, "No se encontró"); return; }
            editor.requestFocus();
            editor.setSelection(at, at + q.length());
            Util.toast(this, "Encontrado");
        });
        d.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
            String q = find.getText().toString();
            if (q.isEmpty()) return;
            String text = editor.getText().toString();
            String r = repl.getText().toString();
            int count = 0, from = 0;
            StringBuilder sb = new StringBuilder();
            while (true) {
                int at = indexOf(text, q, from, cs.isChecked());
                if (at < 0) { sb.append(text, from, text.length()); break; }
                sb.append(text, from, at).append(r);
                from = at + q.length();
                count++;
            }
            if (count > 0) editor.setText(sb.toString());
            Util.toast(this, count + (count == 1 ? " reemplazo" : " reemplazos"));
        });
    }

    private static int indexOf(String text, String q, int from, boolean cs) {
        return cs ? text.indexOf(q, from) : text.toLowerCase(Locale.ROOT).indexOf(q.toLowerCase(Locale.ROOT), from);
    }

    private void saveText() {
        if (origin == null) { saveTextAs(); return; }
        try { write(origin); dirty = false; Util.toast(this, "Guardado"); }
        catch (IOException e) { Util.toast(this, "No se pudo guardar. Usa «Guardar como»."); }
    }

    private void saveTextAs() {
        String base = docName.replaceAll("\\.[^.]+$", "");
        String ext = docName.contains(".") ? docName.substring(docName.lastIndexOf('.')) : ".txt";
        Util.ask(this, "Guardar como", null, "Nombre", "Guardar", base, s -> {
            String n = s.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
            if (n.isEmpty()) return;
            if (!n.contains(".")) n += ext;
            File dir = new File(Util.ROOT, "Documents");
            dir.mkdirs();
            File out = Util.unique(dir, n);
            try {
                write(out);
                Util.scan(this, out);
                origin = out;
                doc = out;
                docName = out.getName();
                dirty = false;
                Util.toast(this, "Guardado en Documents/" + out.getName());
            } catch (IOException e) { Util.toast(this, "No se pudo guardar"); }
        });
    }

    private void write(File f) throws IOException {
        try (OutputStream o = new FileOutputStream(f)) { o.write(editor.getText().toString().getBytes("UTF-8")); }
    }

    private void shareText() {
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, editor.getText().toString())
                .putExtra(Intent.EXTRA_SUBJECT, docName);
        startActivity(Intent.createChooser(i, "Enviar texto"));
    }

    private void backFromText() {
        if (dirty && editor.length() > 0) {
            new Dlg(this).setMessage("Tienes cambios sin guardar.")
                    .setPositiveButton("Guardar", (d, w) -> { saveText(); if (!dirty) home(); })
                    .setNegativeButton("Descartar", (d, w) -> home())
                    .setNeutralButton("Seguir", null).show();
        } else home();
    }

    @Override public void onBackPressed() {
        if (homeDrawer != null) closeHomeDrawer();
        else if (renderer != null) backFromPdf();
        else if (editor != null) backFromText();
        else finish();
    }
}
