package com.duck.gallery;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.InputType;
import android.view.*;
import android.webkit.*;
import android.widget.*;

import org.json.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** Reader for reflowable books (EPUB, DOCX, RTF, TXT, HTML) drawn in a WebView with local content only. */
public class ReaderActivity extends Activity {
    private static final String HOST = "archivitos.local";
    private static final int PICK_BG = 81;

    private ReadLib.Rec rec;
    private Book book;
    private ReadLib.Marks marks;
    private FrameLayout root;
    private ImageView bgImage;
    private Web web;
    private LinearLayout top, bottom, ttsBar;
    private SeekBar seek;
    private TextView titleView, chapView, pageView;
    private ImageView bmIcon;
    private View loading;
    private final Handler h = new Handler(Looper.getMainLooper());
    private String readerJs = "";
    private int chapter, curPage, curPages = 1;
    private float curFrac;
    private boolean barsOn, selecting, autoOn, draggingSeek, started;
    private ReadLib.Session session;
    private long lastSave;
    private final ArrayDeque<float[]> linkBack = new ArrayDeque<>();
    private JSONObject pendingStart;
    private String pendingFind;
    private int pendingNth;

    // ---------- lifecycle ----------
    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        rec = ReadLib.byId(getIntent().getStringExtra("id"));
        if (rec == null) { finish(); return; }
        try { readerJs = new String(BookEngine.readAll(getAssets().open("reader.js"), 1 << 20), "UTF-8"); } catch (IOException e) { finish(); return; }
        buildUi();
        applyWindow();
        marks = ReadLib.marks(rec.id);
        session = new ReadLib.Session(rec);
        new Thread(() -> {
            File dir = new File(getCacheDir(), "read/" + rec.id);
            File old = new File(getCacheDir(), "read");
            pruneCache(old, rec.id);
            try {
                Book bk = BookEngine.open(new File(rec.path), dir, false);
                runOnUiThread(() -> bookReady(bk));
            } catch (IOException | RuntimeException e) {
                runOnUiThread(() -> new Dlg(this).setTitle("No se pudo abrir").setMessage(String.valueOf(e.getMessage()))
                        .setPositiveButton("Cerrar", (d, w) -> finish()).setCancelable(false).show());
            }
        }).start();
    }

    private static void pruneCache(File dir, String keep) {
        File[] fs = dir.listFiles();
        if (fs == null || fs.length < 6) return;
        Arrays.sort(fs, (a, c) -> Long.compare(c.lastModified(), a.lastModified()));
        for (int i = 4; i < fs.length; i++) if (!fs[i].getName().equals(keep)) deleteTree(fs[i]);
    }

    static void deleteTree(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File x : k) deleteTree(x);
        f.delete();
    }

    private void bookReady(Book bk) {
        book = bk;
        if (rec.title.isEmpty()) rec.title = bk.title;
        titleView.setText(rec.title);
        chapter = Math.max(0, Math.min(bk.chapters.size() - 1, rec.chapter));
        JSONObject st = new JSONObject();
        try { st.put("frac", rec.within); } catch (JSONException ignored) { }
        load(chapter, st);
    }

    @Override protected void onResume() {
        super.onResume();
        web.onResume();
        web.resumeTimers();
        if (session != null) session.resume();
        applyWindow();
        h.postDelayed(poll, 900);
    }

    @Override protected void onPause() {
        super.onPause();
        h.removeCallbacks(poll);
        h.removeCallbacks(autoTurn);
        if (tts != null && ttsOn) ttsPause();
        if (session != null) session.pause(this);
        saveNow();
        web.onPause();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (tts != null) { tts.stop(); tts.shutdown(); }
        if (web != null) { web.stopLoading(); root.removeView(web); web.destroy(); }
        if (book != null) book.close();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) { if (session != null) session.touch(); return super.dispatchTouchEvent(e); }

    @Override public void onBackPressed() {
        if (barsOn) { showBars(false); return; }
        if (!linkBack.isEmpty()) {
            float[] p = linkBack.pop();
            JSONObject st = new JSONObject();
            try { st.put("frac", p[1]); } catch (JSONException ignored) { }
            load((int) p[0], st);
            return;
        }
        super.onBackPressed();
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (ReadPrefs.volumeKeys(this) && (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP)) {
            turn(code == KeyEvent.KEYCODE_VOLUME_DOWN ? 1 : -1);
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override public boolean onKeyUp(int code, KeyEvent e) {
        if (ReadPrefs.volumeKeys(this) && (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP)) return true;
        return super.onKeyUp(code, e);
    }

    // ---------- UI ----------
    private int dp(float v) { return Ui.dp(this, v); }

    private void buildUi() {
        root = new FrameLayout(this);
        bgImage = new ImageView(this);
        bgImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        root.addView(bgImage, -1, -1);
        web = new Web();
        root.addView(web, -1, -1);

        loading = Ui.text(this, "Abriendo…", 15, 0xFF999999, Gravity.CENTER);
        root.addView(loading, -1, -1);

        top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(Look.topBar());
        top.setPadding(dp(4), statusBar(), dp(4), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, this::finish), dp(48), dp(48));
        titleView = Ui.text(this, rec.title, 16, Look.text(), Gravity.START | Gravity.CENTER_VERTICAL);
        titleView.setSingleLine();
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(Ui.icon(this, R.drawable.ic_search, this::searchDialog), dp(48), dp(48));
        bmIcon = Ui.icon(this, R.drawable.ic_bookmark, this::toggleBookmark);
        top.addView(bmIcon, dp(48), dp(48));
        top.addView(Ui.icon(this, R.drawable.ic_more, this::toolsMenu), dp(48), dp(48));
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        root.addView(top, tl);

        bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setBackgroundColor(Look.bar());
        bottom.setPadding(dp(12), dp(6), dp(12), navBar() + dp(4));
        LinearLayout labels = new LinearLayout(this);
        chapView = Ui.text(this, "", 12, 0xFF999999, Gravity.START);
        chapView.setSingleLine();
        chapView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        pageView = Ui.text(this, "", 12, 0xFF999999, Gravity.END);
        labels.addView(chapView, new LinearLayout.LayoutParams(0, -2, 1));
        labels.addView(pageView);
        bottom.addView(labels);
        seek = new SeekBar(this);
        seek.setMax(1000);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) { if (user) pageView.setText(v / 10 + " %"); }
            @Override public void onStartTrackingTouch(SeekBar s) { draggingSeek = true; }
            @Override public void onStopTrackingTouch(SeekBar s) { draggingSeek = false; seekTo(s.getProgress() / 1000f); }
        });
        bottom.addView(seek, -1, dp(36));
        LinearLayout tools = new LinearLayout(this);
        tools.setGravity(Gravity.CENTER);
        tools.addView(Ui.icon(this, R.drawable.ic_list, this::tocDialog), dp(52), dp(48));
        tools.addView(Ui.icon(this, R.drawable.ic_bookmark, this::marksDialog), dp(52), dp(48));
        tools.addView(Ui.icon(this, R.drawable.ic_highlighter, this::highlightsDialog), dp(52), dp(48));
        tools.addView(Ui.icon(this, R.drawable.ic_volume, this::ttsToggle), dp(52), dp(48));
        tools.addView(Ui.icon(this, R.drawable.ic_tune, this::settingsDialog), dp(52), dp(48));
        bottom.addView(tools, -1, -2);
        root.addView(bottom, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        ttsBar = new LinearLayout(this);
        ttsBar.setGravity(Gravity.CENTER);
        ttsBar.setBackground(Ui.round(this, Look.bar() | 0xFF000000, 30));
        ttsBar.setPadding(dp(8), dp(2), dp(8), dp(2));
        ttsBar.addView(Ui.icon(this, R.drawable.ic_prev, () -> ttsSkip(-1)), dp(48), dp(48));
        ttsPlay = Ui.icon(this, R.drawable.ic_pause, () -> { if (ttsOn) ttsPause(); else ttsResume(); });
        ttsBar.addView(ttsPlay, dp(48), dp(48));
        ttsBar.addView(Ui.icon(this, R.drawable.ic_next, () -> ttsSkip(1)), dp(48), dp(48));
        ttsBar.addView(Ui.icon(this, R.drawable.ic_speed, this::ttsSpeedDialog), dp(48), dp(48));
        ttsBar.addView(Ui.icon(this, R.drawable.ic_close, this::ttsStop), dp(48), dp(48));
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        tp.bottomMargin = navBar() + dp(24);
        root.addView(ttsBar, tp);
        ttsBar.setVisibility(View.GONE);

        top.setVisibility(View.GONE);
        bottom.setVisibility(View.GONE);
        setContentView(root);
        paintTheme();
    }

    private ImageView ttsPlay;

    private int statusBar() { int r = getResources().getIdentifier("status_bar_height", "dimen", "android"); return r > 0 ? getResources().getDimensionPixelSize(r) : dp(24); }
    private int navBar() { int r = getResources().getIdentifier("navigation_bar_height", "dimen", "android"); return r > 0 ? getResources().getDimensionPixelSize(r) : 0; }

    private void paintTheme() {
        root.setBackgroundColor(ReadPrefs.bg(this));
        String img = ReadPrefs.bgImage(this);
        if (!img.isEmpty() && new File(img).isFile()) { bgImage.setImageURI(Uri.fromFile(new File(img))); bgImage.setVisibility(View.VISIBLE); }
        else { bgImage.setImageDrawable(null); bgImage.setVisibility(View.GONE); }
        ((TextView) loading).setTextColor(ReadPrefs.fg(this));
    }

    private void applyWindow() {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        int br = ReadPrefs.brightness(this);
        lp.screenBrightness = br < 0 ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : Math.max(0.02f, br / 100f);
        getWindow().setAttributes(lp);
        int o = ReadPrefs.orient(this);
        setRequestedOrientation(o == 1 ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT : o == 2 ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        boolean light = !ReadPrefs.dark(this);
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
        if (on) updateBookmarkIcon();
    }

    // ---------- web view ----------
    private final class Web extends WebView {
        private final GestureDetector gd;
        private boolean hadSelection;

        Web() {
            super(ReaderActivity.this);
            setBackgroundColor(0);
            WebSettings s = getSettings();
            s.setJavaScriptEnabled(true);
            s.setAllowFileAccess(false);
            s.setAllowContentAccess(false);
            s.setBlockNetworkLoads(true);
            s.setDomStorageEnabled(false);
            s.setSupportZoom(false);
            s.setBuiltInZoomControls(false);
            s.setTextZoom(100);
            s.setSaveFormData(false);
            s.setGeolocationEnabled(false);
            s.setMediaPlaybackRequiresUserGesture(true);
            setHorizontalScrollBarEnabled(false);
            setVerticalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
            setLongClickable(true);
            setWebViewClient(new WebViewClient() {
                @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) { return serve(r.getUrl()); }
                @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { link(r.getUrl()); return true; }
                @Override public void onPageFinished(WebView v, String url) { pageLoaded(); }
            });
            gd = new GestureDetector(ReaderActivity.this, new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onSingleTapUp(MotionEvent e) { if (!selecting && !hadSelection) tapAt(e.getX(), e.getY()); hadSelection = false; return false; }
                @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                    if (selecting || a == null || b == null || ReadPrefs.scrollMode(ReaderActivity.this)) return false;
                    float dx = b.getX() - a.getX(), dy = b.getY() - a.getY();
                    if (Math.abs(dx) > dp(70) && Math.abs(dx) > Math.abs(dy) * 1.6f && Math.abs(vx) > 600) { turn(dx < 0 ? 1 : -1); return true; }
                    return false;
                }
            });
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) hadSelection = selecting;
            gd.onTouchEvent(e);
            return super.onTouchEvent(e);
        }

        @Override public boolean performClick() { return super.performClick(); }

        @Override public boolean onCheckIsTextEditor() { return false; }

        @Override public ActionMode startActionMode(ActionMode.Callback cb, int type) {
            return super.startActionMode(new ActionMode.Callback2() {
                @Override public boolean onCreateActionMode(ActionMode m, Menu menu) {
                    boolean r = cb.onCreateActionMode(m, menu);
                    menu.add(0, 9001, 0, "Resaltar");
                    menu.add(0, 9002, 1, "Nota");
                    menu.add(0, 9003, 2, "Definir");
                    menu.add(0, 9004, 3, "Traducir");
                    menu.add(0, 9005, 4, "Compartir");
                    menu.add(0, 9006, 5, "Leer en voz alta");
                    selecting = true;
                    return r;
                }
                @Override public boolean onPrepareActionMode(ActionMode m, Menu menu) { return cb.onPrepareActionMode(m, menu); }
                @Override public boolean onActionItemClicked(ActionMode m, MenuItem item) {
                    int id = item.getItemId();
                    if (id >= 9001 && id <= 9006) { selectionAction(id); m.finish(); return true; }
                    return cb.onActionItemClicked(m, item);
                }
                @Override public void onDestroyActionMode(ActionMode m) { cb.onDestroyActionMode(m); selecting = false; }
                @Override public void onGetContentRect(ActionMode m, View v, Rect out) {
                    if (cb instanceof ActionMode.Callback2) ((ActionMode.Callback2) cb).onGetContentRect(m, v, out); else super.onGetContentRect(m, v, out);
                }
            }, type);
        }
    }

    private static final Pattern SELF_CLOSE = Pattern.compile("<(div|span|a|p|section|h[1-6]|li|ul|ol|td|tr|table|b|i|em|strong|title|nav|aside|figure|figcaption|header|footer|article|blockquote|pre|code|label|button|u|s|sup|sub|small|body|head|html)(\\s[^>]*?)?/>", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCRIPT = Pattern.compile("<script\\b.*?</script\\s*>|<script\\b[^>]*/>|<iframe\\b.*?</iframe\\s*>|<object\\b.*?</object\\s*>|<embed\\b[^>]*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern HANDLER = Pattern.compile("\\son[a-z]+\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)", Pattern.CASE_INSENSITIVE);

    static String sanitize(String s) {
        s = SCRIPT.matcher(s).replaceAll("");
        s = HANDLER.matcher(s).replaceAll("");
        s = s.replaceAll("(?i)(href|src)\\s*=\\s*([\"'])\\s*javascript:[^\"']*\\2", "$1=$2#$2");
        return SELF_CLOSE.matcher(s).replaceAll("<$1$2></$1>");
    }

    private WebResourceResponse serve(Uri u) {
        Map<String, String> hd = new HashMap<>();
        if (!HOST.equals(u.getHost()) || book == null) return new WebResourceResponse("text/plain", "utf-8", 403, "Blocked", hd, new ByteArrayInputStream(new byte[0]));
        String p = u.getPath() == null ? "" : u.getPath().substring(1);
        try {
            String mime = Book.mime(p);
            InputStream in = book.open(p);
            if (mime.equals("text/html") || mime.equals("application/xhtml+xml")) {
                String s = BookEngine.decodeText(BookEngine.readAll(in, 40 << 20));
                return new WebResourceResponse("text/html", "utf-8", 200, "OK", hd, new ByteArrayInputStream(sanitize(s).getBytes(StandardCharsets.UTF_8)));
            }
            return new WebResourceResponse(mime, null, 200, "OK", hd, in);
        } catch (IOException | RuntimeException e) {
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not found", hd, new ByteArrayInputStream(new byte[0]));
        }
    }

    private void link(Uri u) {
        if (HOST.equals(u.getHost()) && book != null) {
            String p = u.getPath() == null ? "" : u.getPath().substring(1);
            int idx = book.chapterOf(p);
            if (idx < 0) { String low = p.toLowerCase(Locale.ROOT); for (int i = 0; i < book.chapters.size(); i++) if (book.chapters.get(i).path.toLowerCase(Locale.ROOT).equals(low)) { idx = i; break; } }
            String frag = u.getFragment();
            if (idx >= 0) {
                linkBack.push(new float[]{chapter, curFrac});
                if (linkBack.size() > 20) linkBack.removeLast();
                if (idx == chapter && frag != null) { eval("__R.anchor(" + JSONObject.quote(frag) + ",'none')", r -> refresh()); return; }
                JSONObject st = new JSONObject();
                try { if (frag != null) st.put("anchor", frag); else st.put("frac", 0); } catch (JSONException ignored) { }
                load(idx, st);
            }
            return;
        }
        String s = u.toString();
        if (s.startsWith("http") || s.startsWith("mailto:")) {
            new Dlg(this).setTitle("Abrir enlace").setMessage(s + "\n\nSe abrirá fuera de Archivitos y necesitará Internet.")
                    .setPositiveButton("Abrir", (d, w) -> { try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (RuntimeException e) { Util.toast(this, "No hay app para abrir el enlace"); } })
                    .setNegativeButton("Cancelar", null).show();
        }
    }

    // ---------- chapters ----------
    private static String unq(String res) {
        if (res == null || res.equals("null")) return "";
        try { Object o = new JSONTokener(res).nextValue(); return o == null ? "" : String.valueOf(o); } catch (JSONException e) { return res; }
    }

    private void eval(String js, ValueCallback<String> cb) { web.evaluateJavascript(js, cb == null ? null : v -> cb.onReceiveValue(unq(v))); }

    private void load(int idx, JSONObject start) {
        if (book == null) return;
        chapter = Math.max(0, Math.min(book.chapters.size() - 1, idx));
        pendingStart = start;
        stopAuto(false);
        web.setVisibility(View.INVISIBLE);
        StringBuilder url = new StringBuilder("https://" + HOST);
        for (String seg : book.chapters.get(chapter).path.split("/")) url.append('/').append(Uri.encode(seg));
        web.loadUrl(url.toString());
    }

    private JSONObject cfg() {
        JSONObject o = new JSONObject();
        try {
            o.put("font", ReadPrefs.FONT_IDS[ReadPrefs.font(this)]).put("size", ReadPrefs.size(this)).put("lh", ReadPrefs.lineHeight(this) / 10f)
                    .put("mh", ReadPrefs.hMargin(this)).put("mv", ReadPrefs.vMargin(this)).put("para", ReadPrefs.para(this) / 10f)
                    .put("justify", ReadPrefs.justify(this)).put("fg", String.format("#%06X", ReadPrefs.fg(this) & 0xFFFFFF))
                    .put("link", String.format("#%06X", ReadPrefs.link(this) & 0xFFFFFF))
                    .put("mode", ReadPrefs.scrollMode(this) ? "scroll" : "paged").put("anim", ReadPrefs.ANIM_IDS[ReadPrefs.anim(this)]);
        } catch (JSONException ignored) { }
        return o;
    }

    private JSONArray chapterHighlights() {
        JSONArray a = new JSONArray();
        for (int i = 0; i < marks.highlights.length(); i++) {
            JSONObject o = marks.highlights.optJSONObject(i);
            if (o != null && o.optInt("chapter") == chapter) {
                try { a.put(new JSONObject().put("id", o.optString("id")).put("start", o.optInt("start")).put("end", o.optInt("end")).put("color", hex(o.optInt("color", HL_COLORS[0])))); } catch (JSONException ignored) { }
            }
        }
        return a;
    }

    private static String hex(int c) { return String.format("rgba(%d,%d,%d,0.55)", c >> 16 & 255, c >> 8 & 255, c & 255); }

    private void pageLoaded() {
        if (book == null) return;
        final JSONObject st = pendingStart == null ? new JSONObject() : pendingStart;
        String js = readerJs + "\n;__R.init(" + cfg() + "," + st + ");";
        eval(js, r -> {
            eval("__R.addHl(" + chapterHighlights() + ")", x -> {
                if (pendingFind != null) { eval("__R.find(" + JSONObject.quote(pendingFind) + "," + pendingNth + ")", null); pendingFind = null; }
                String hl = st.optString("hl", "");
                if (!hl.isEmpty()) eval("__R.showHl(" + JSONObject.quote(hl) + ")", null);
                web.setVisibility(View.VISIBLE);
                loading.setVisibility(View.GONE);
                started = true;
                refresh();
                if (ttsWanted) { ttsWanted = false; ttsLoadList(true); }
                else if (autoOn) startAuto();
            });
        });
    }

    private void refresh() {
        eval("__R.state()", s -> {
            try {
                JSONObject o = new JSONObject(s);
                curPage = o.optInt("page"); curPages = o.optInt("pages", 1); curFrac = (float) o.optDouble("frac", 0);
                float prog = book.progress(chapter, curFrac);
                rec.chapter = chapter; rec.within = curFrac; rec.progress = prog;
                if (chapter == book.chapters.size() - 1 && prog >= 0.985f && !rec.finished) { rec.finished = true; Util.toast(this, "Terminaste este libro 🎉"); }
                if (!draggingSeek) seek.setProgress((int) (prog * 1000));
                Book.Chap c = book.chapters.get(chapter);
                chapView.setText(chapterTitle());
                if (!draggingSeek) pageView.setText(ReadPrefs.scrollMode(this) ? (int) (prog * 100) + " %" : (curPage + 1) + "/" + curPages + " · " + (int) (prog * 100) + " %");
                updateBookmarkIcon();
                long now = System.currentTimeMillis();
                if (now - lastSave > 4000) { lastSave = now; saveNow(); }
            } catch (JSONException ignored) { }
        });
    }

    private String chapterTitle() {
        for (Book.Toc t : book.toc) if (t.chapter == chapter) return t.label;
        String c = book.chapters.get(chapter).title;
        if (!c.isEmpty()) return c;
        String last = "";
        for (Book.Toc t : book.toc) { if (t.chapter > chapter) break; last = t.label; }
        return last.isEmpty() ? "Capítulo " + (chapter + 1) : last;
    }

    private void saveNow() {
        if (rec == null || !started) return;
        rec.opened = System.currentTimeMillis();
        ReadLib.save();
        ReadLib.saveMarks(rec.id, marks);
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (started && !isFinishing()) {
                if (ReadPrefs.scrollMode(ReaderActivity.this) || autoOn) {
                    refresh();
                    if (autoOn && ReadPrefs.scrollMode(ReaderActivity.this)) eval("__R.atEnd()", r -> { if ("true".equals(r)) turn(1); });
                }
                if (session != null && System.currentTimeMillis() % 60000 < 1000) goalCheck();
            }
            h.postDelayed(this, 900);
        }
    };

    private void goalCheck() {
        if (session == null) return;
        session.flush(this);
        int goal = ReadLib.goalMinutes(this) * 60;
        Integer t = ReadLib.days().get(ReadLib.today());
        String last = ReadPrefs.p(this).getString("goalDay", "");
        if (t != null && t >= goal && !last.equals(ReadLib.today())) {
            ReadPrefs.p(this).edit().putString("goalDay", ReadLib.today()).apply();
            Util.toast(this, "¡Meta de lectura de hoy cumplida! 🎯");
        }
    }

    // ---------- navigation ----------
    private void turn(int d) {
        if (!started || book == null) return;
        eval("__R.step(" + d + ")", r -> {
            if ("end".equals(r)) {
                if (chapter + 1 < book.chapters.size()) { JSONObject st = new JSONObject(); try { st.put("frac", 0); } catch (JSONException ignored) { } load(chapter + 1, st); }
                else { Util.toast(this, "Fin del libro"); if (!rec.finished && book.progress(chapter, 1) > 0.97f) { rec.finished = true; saveNow(); } stopAuto(true); }
            } else if ("start".equals(r)) {
                if (chapter > 0) { JSONObject st = new JSONObject(); try { st.put("frac", 1); } catch (JSONException ignored) { } load(chapter - 1, st); }
            } else h.postDelayed(this::refresh, ReadPrefs.scrollMode(this) ? 120 : 300);
        });
    }

    private void seekTo(float p) {
        if (book == null) return;
        int ch = 0;
        for (int i = 0; i < book.chapters.size(); i++) if (book.before(i) <= p + 1e-6) ch = i;
        float a = book.before(ch), b = ch + 1 < book.chapters.size() ? book.before(ch + 1) : 1f;
        float within = b > a ? Math.max(0, Math.min(1, (p - a) / (b - a))) : 0;
        if (ch == chapter) eval("__R.setFraction(" + within + ",'none')", r -> refresh());
        else { JSONObject st = new JSONObject(); try { st.put("frac", within); } catch (JSONException ignored) { } load(ch, st); }
    }

    private void tapAt(float x, float y) {
        float d = getResources().getDisplayMetrics().density;
        eval("__R.hit(" + x / d + "," + y / d + ")", r -> {
            if (r.startsWith("H:")) { highlightDialog(r.substring(2)); return; }
            if (r.equals("L")) return;
            if (barsOn) { showBars(false); return; }
            float w = web.getWidth();
            if (x < w * 0.28f) turn(-1); else if (x > w * 0.72f) turn(1); else showBars(true);
        });
    }

    // ---------- bookmarks ----------
    private JSONObject bookmarkHere() {
        for (int i = 0; i < marks.bookmarks.length(); i++) {
            JSONObject o = marks.bookmarks.optJSONObject(i);
            if (o == null || o.optInt("chapter") != chapter) continue;
            float tol = ReadPrefs.scrollMode(this) ? 0.02f : 0.9f / Math.max(1, curPages - 1 <= 0 ? 1 : curPages - 1);
            if (Math.abs(o.optDouble("frac") - curFrac) <= tol) return o;
        }
        return null;
    }

    private void updateBookmarkIcon() { bmIcon.setColorFilter(bookmarkHere() != null ? Ui.BLUE : Look.text()); }

    private void toggleBookmark() {
        JSONObject here = bookmarkHere();
        if (here != null) { ReadLib.removeAt(marks.bookmarks, here.optString("id")); Util.toast(this, "Marcador quitado"); updateBookmarkIcon(); saveNow(); return; }
        eval("__R.excerpt()", ex -> {
            try {
                marks.bookmarks.put(new JSONObject().put("id", ReadLib.newId()).put("chapter", chapter).put("frac", curFrac).put("text", ex)
                        .put("progress", book.progress(chapter, curFrac)).put("time", System.currentTimeMillis()));
            } catch (JSONException ignored) { }
            Util.toast(this, "Marcador guardado");
            updateBookmarkIcon();
            saveNow();
        });
    }

    private interface Pick { void pick(int i); }

    private void listDialog(String title, List<String> items, Pick pick, Pick longPick, String empty) {
        if (items.isEmpty()) { new Dlg(this).setTitle(title).setMessage(empty).setPositiveButton("Cerrar", null).show(); return; }
        ListView lv = new ListView(this);
        lv.setDivider(null);
        final Dialog[] dd = new Dialog[1];
        lv.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return items.size(); }
            @Override public Object getItem(int i) { return items.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View v, ViewGroup g) {
                TextView t = v instanceof TextView ? (TextView) v : new TextView(ReaderActivity.this);
                t.setTextColor(Look.text()); t.setTextSize(14); t.setPadding(dp(8), dp(10), dp(8), dp(10));
                String s = items.get(i);
                int lvl = 0; while (s.startsWith("\u0001")) { lvl++; s = s.substring(1); }
                t.setPadding(dp(8 + lvl * 16), dp(10), dp(8), dp(10));
                t.setText(s);
                return t;
            }
        });
        lv.setOnItemClickListener((p, v, i, id) -> { if (dd[0] != null) dd[0].dismiss(); pick.pick(i); });
        if (longPick != null) lv.setOnItemLongClickListener((p, v, i, id) -> { longPick.pick(i); if (dd[0] != null) dd[0].dismiss(); return true; });
        dd[0] = new Dlg(this).setTitle(title).setView(lv).setPositiveButton("Cerrar", null).show();
    }

    private void marksDialog() {
        List<String> items = new ArrayList<>();
        for (int i = 0; i < marks.bookmarks.length(); i++) {
            JSONObject o = marks.bookmarks.optJSONObject(i);
            items.add(Math.round(o.optDouble("progress") * 100) + " %  ·  " + o.optString("text") + "…");
        }
        listDialog("Marcadores (mantén pulsado para borrar)", items, i -> {
            JSONObject o = marks.bookmarks.optJSONObject(i);
            JSONObject st = new JSONObject();
            try { st.put("frac", o.optDouble("frac")); } catch (JSONException ignored) { }
            linkBack.push(new float[]{chapter, curFrac});
            load(o.optInt("chapter"), st);
            showBars(false);
        }, i -> new Dlg(this).setTitle("¿Borrar marcador?").setPositiveButton("Borrar", (d, w) -> { marks.bookmarks.remove(i); saveNow(); updateBookmarkIcon(); }).setNegativeButton("Cancelar", null).show(),
                "Aún no hay marcadores. Toca la cinta de arriba para guardar uno en esta página.");
    }

    // ---------- highlights and notes ----------
    static final int[] HL_COLORS = {0xFFFFD54F, 0xFF81C784, 0xFF64B5F6, 0xFFF48FB1, 0xFFFFB74D};

    private JSONObject hlById(String id) {
        for (int i = 0; i < marks.highlights.length(); i++) { JSONObject o = marks.highlights.optJSONObject(i); if (o != null && id.equals(o.optString("id"))) return o; }
        return null;
    }

    private void selectionAction(int id) {
        eval("__R.selection()", r -> {
            if (r.isEmpty()) return;
            try {
                JSONObject sel = new JSONObject(r);
                String text = sel.optString("text").trim();
                if (text.isEmpty()) return;
                switch (id) {
                    case 9001: createHighlight(sel, false); break;
                    case 9002: createHighlight(sel, true); break;
                    case 9003: lookupDialog(text, true); break;
                    case 9004: lookupDialog(text, false); break;
                    case 9005: shareText(text); break;
                    case 9006: speakText(text); break;
                    default: break;
                }
            } catch (JSONException ignored) { }
        });
    }

    private void createHighlight(JSONObject sel, boolean askNote) {
        String id = ReadLib.newId();
        try {
            JSONObject o = new JSONObject().put("id", id).put("chapter", chapter).put("start", sel.optInt("start")).put("end", sel.optInt("end"))
                    .put("text", sel.optString("text")).put("color", HL_COLORS[0]).put("note", "").put("time", System.currentTimeMillis())
                    .put("progress", book.progress(chapter, curFrac));
            marks.highlights.put(o);
            eval("__R.clearSelection();__R.addHl([{id:" + JSONObject.quote(id) + ",start:" + sel.optInt("start") + ",end:" + sel.optInt("end") + ",color:" + JSONObject.quote(hex(HL_COLORS[0])) + "}])", null);
            saveNow();
            if (askNote) highlightDialog(id);
        } catch (JSONException ignored) { }
    }

    private void highlightDialog(String id) {
        JSONObject o = hlById(id);
        if (o == null) return;
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(20), dp(4), dp(20), 0);
        TextView q = Ui.text(this, "“" + o.optString("text") + "”", 14, Look.text(), Gravity.START);
        q.setMaxLines(6);
        q.setTypeface(Typeface.create(Typeface.SERIF, Typeface.ITALIC));
        l.addView(q);
        LinearLayout colors = new LinearLayout(this);
        colors.setPadding(0, dp(12), 0, dp(8));
        for (int c : HL_COLORS) {
            View v = new View(this);
            v.setBackground(Ui.round(this, c, 16));
            v.setOnClickListener(x -> {
                try { o.put("color", c); } catch (JSONException ignored) { }
                eval("__R.colorHl(" + JSONObject.quote(id) + "," + JSONObject.quote(hex(c)) + ")", null);
                saveNow();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(34), dp(34));
            lp.rightMargin = dp(10);
            colors.addView(v, lp);
        }
        l.addView(colors);
        EditText note = new EditText(this);
        note.setHint("Escribe una nota…");
        note.setText(o.optString("note"));
        note.setTextColor(Look.text());
        note.setMinLines(2);
        note.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        l.addView(note);
        new Dlg(this).setTitle("Resaltado").setView(l)
                .setPositiveButton("Guardar", (d, w) -> { try { o.put("note", note.getText().toString().trim()); } catch (JSONException ignored) { } saveNow(); })
                .setNegativeButton("Borrar resaltado", (d, w) -> { ReadLib.removeAt(marks.highlights, id); eval("__R.removeHl(" + JSONObject.quote(id) + ")", null); saveNow(); })
                .setNeutralButton("Compartir", (d, w) -> shareText(o.optString("text") + (o.optString("note").isEmpty() ? "" : "\n\nMi nota: " + o.optString("note")))).show();
    }

    private void highlightsDialog() {
        List<String> items = new ArrayList<>();
        List<JSONObject> list = new ArrayList<>();
        for (int i = 0; i < marks.highlights.length(); i++) list.add(marks.highlights.optJSONObject(i));
        Collections.sort(list, (a, b) -> Float.compare((float) a.optDouble("progress"), (float) b.optDouble("progress")));
        for (JSONObject o : list) items.add("“" + o.optString("text").replaceAll("\\s+", " ") + "”" + (o.optString("note").isEmpty() ? "" : "\n✎ " + o.optString("note")));
        listDialog("Resaltados y notas (mantén para borrar)", items, i -> {
            JSONObject o = list.get(i);
            JSONObject st = new JSONObject();
            try { st.put("hl", o.optString("id")); st.put("frac", 0); } catch (JSONException ignored) { }
            linkBack.push(new float[]{chapter, curFrac});
            load(o.optInt("chapter"), st);
            showBars(false);
        }, i -> new Dlg(this).setTitle("¿Borrar este resaltado?").setPositiveButton("Borrar", (d, w) -> { ReadLib.removeAt(marks.highlights, list.get(i).optString("id")); eval("__R.removeHl(" + JSONObject.quote(list.get(i).optString("id")) + ")", null); saveNow(); }).setNegativeButton("Cancelar", null).show(),
                "Selecciona un texto y elige Resaltar o Nota.");
    }

    private void exportHighlights() {
        StringBuilder sb = new StringBuilder("Resaltados de «" + rec.title + "»" + (rec.author.isEmpty() ? "" : " — " + rec.author) + "\n\n");
        for (int i = 0; i < marks.highlights.length(); i++) {
            JSONObject o = marks.highlights.optJSONObject(i);
            sb.append("• ").append(o.optString("text").replaceAll("\\s+", " ")).append("\n");
            if (!o.optString("note").isEmpty()) sb.append("   Nota: ").append(o.optString("note")).append("\n");
        }
        if (marks.highlights.length() == 0) { Util.toast(this, "No hay resaltados"); return; }
        shareText(sb.toString());
    }

    private void shareText(String t) {
        String full = "“" + t.trim() + "”\n— " + rec.title + (rec.author.isEmpty() ? "" : ", " + rec.author);
        if (t.startsWith("Resaltados de")) full = t;
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, full), "Compartir fragmento"));
    }

    // ---------- dictionary and translation ----------
    private void lookupDialog(String text, boolean define) {
        TextView tv = Ui.text(this, "Buscando…", 15, Look.text(), Gravity.START);
        tv.setPadding(dp(22), dp(8), dp(22), dp(8));
        tv.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        String word = define ? text.trim().split("\\s+")[0] : text.trim();
        Runnable run = () -> {
            tv.setText("Buscando…");
            Lookup.Result cb = (res, err) -> runOnUiThread(() -> tv.setText(err != null ? err : res));
            if (define) Lookup.define(word, ReadPrefs.dictLang(this), cb); else Lookup.translate(word, ReadPrefs.targetLang(this), cb);
        };
        run.run();
        new Dlg(this).setTitle(define ? "Diccionario: " + word : "Traducción").setView(sv)
                .setPositiveButton("Cerrar", null)
                .setNeutralButton("Idioma…", (d, w) -> {
                    String[] names = new String[Lookup.LANGS.length];
                    for (int i = 0; i < names.length; i++) names[i] = Lookup.LANGS[i][1];
                    new Dlg(this).setTitle(define ? "Idioma del diccionario" : "Traducir a").setItems(names, (d2, i) -> {
                        ReadPrefs.p(this).edit().putString(define ? "dictLang" : "tgtLang", Lookup.LANGS[i][0]).apply();
                        lookupDialog(text, define);
                    }).show();
                }).show();
        if (define) Util.toast(this, "El diccionario usa Internet (Wikcionario)");
    }

    // ---------- search ----------
    private void searchDialog() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(16), 0, dp(16), 0);
        EditText q = new EditText(this);
        q.setHint("Palabra o frase");
        q.setSingleLine();
        q.setTextColor(Look.text());
        q.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        l.addView(q);
        ListView lv = new ListView(this);
        lv.setDivider(null);
        l.addView(lv, -1, dp(320));
        final List<int[]> hits = new ArrayList<>();
        final List<String> snippets = new ArrayList<>();
        final String[] last = {""};
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, snippets) {
            @Override public View getView(int i, View v, ViewGroup g) {
                TextView t = (TextView) super.getView(i, v, g);
                t.setTextColor(Look.text()); t.setTextSize(13); t.setMaxLines(3);
                return t;
            }
        };
        lv.setAdapter(ad);
        final Dialog[] dd = new Dialog[1];
        final int[] gen = {0};
        q.setOnEditorActionListener((v, a, e) -> {
            String s = q.getText().toString().trim();
            if (s.length() < 2) { Util.toast(this, "Escribe al menos 2 letras"); return true; }
            last[0] = s;
            hits.clear(); snippets.clear(); snippets.add("Buscando…"); ad.notifyDataSetChanged();
            final int g = ++gen[0];
            new Thread(() -> {
                List<int[]> hh = new ArrayList<>();
                List<String> ss = new ArrayList<>();
                Pattern p = BookEngine.searchPattern(s);
                outer:
                for (int c = 0; c < book.chapters.size(); c++) {
                    try {
                        String txt = BookEngine.plainText(BookEngine.decodeText(BookEngine.readAll(book.open(book.chapters.get(c).path), 40 << 20)));
                        Matcher m = p.matcher(txt);
                        int n = 0;
                        while (m.find()) {
                            int s0 = Math.max(0, m.start() - 35), s1 = Math.min(txt.length(), m.end() + 45);
                            hh.add(new int[]{c, n++});
                            ss.add((s0 > 0 ? "…" : "") + txt.substring(s0, s1).replaceAll("\\s+", " ") + (s1 < txt.length() ? "…" : ""));
                            if (hh.size() >= 300) break outer;
                        }
                    } catch (IOException | RuntimeException ignored) { }
                }
                runOnUiThread(() -> {
                    if (g != gen[0]) return;
                    hits.clear(); hits.addAll(hh); snippets.clear(); snippets.addAll(ss);
                    if (ss.isEmpty()) snippets.add("Sin resultados");
                    ad.notifyDataSetChanged();
                });
            }).start();
            return true;
        });
        lv.setOnItemClickListener((p, v, i, id) -> {
            if (i >= hits.size()) return;
            int[] hit = hits.get(i);
            if (dd[0] != null) dd[0].dismiss();
            linkBack.push(new float[]{chapter, curFrac});
            if (hit[0] == chapter) eval("__R.find(" + JSONObject.quote(last[0]) + "," + hit[1] + ")", r -> refresh());
            else { pendingFind = last[0]; pendingNth = hit[1]; load(hit[0], new JSONObject()); }
            showBars(false);
        });
        dd[0] = new Dlg(this).setTitle("Buscar en el libro").setView(l).setPositiveButton("Cerrar", null).show();
        q.requestFocus();
    }

    // ---------- table of contents ----------
    private void tocDialog() {
        List<String> items = new ArrayList<>();
        final List<Object[]> targets = new ArrayList<>();
        if (!book.toc.isEmpty()) {
            for (Book.Toc t : book.toc) { StringBuilder s = new StringBuilder(); for (int i = 0; i < t.level; i++) s.append('\u0001'); items.add(s + t.label); targets.add(new Object[]{t.chapter, t.fragment}); }
            show(items, targets);
        } else if (book.chapters.size() > 1) {
            for (int i = 0; i < book.chapters.size(); i++) { String t = book.chapters.get(i).title; items.add(t.isEmpty() ? "Capítulo " + (i + 1) : t); targets.add(new Object[]{i, ""}); }
            show(items, targets);
        } else {
            eval("__R.headings()", r -> {
                try {
                    JSONArray a = new JSONArray(r);
                    for (int i = 0; i < a.length(); i++) { JSONObject o = a.getJSONObject(i); StringBuilder s = new StringBuilder(); for (int k = 0; k < o.optInt("l"); k++) s.append('\u0001'); items.add(s + o.optString("t")); targets.add(new Object[]{chapter, o.optString("id")}); }
                } catch (JSONException ignored) { }
                show(items, targets);
            });
        }
    }

    private void show(List<String> items, List<Object[]> targets) {
        listDialog("Índice", items, i -> {
            int ch = (Integer) targets.get(i)[0];
            String frag = (String) targets.get(i)[1];
            linkBack.push(new float[]{chapter, curFrac});
            if (ch == chapter && !frag.isEmpty()) eval("__R.anchor(" + JSONObject.quote(frag) + ",'none')", r -> refresh());
            else { JSONObject st = new JSONObject(); try { if (frag.isEmpty()) st.put("frac", 0); else st.put("anchor", frag); } catch (JSONException ignored) { } load(ch, st); }
            showBars(false);
        }, null, "Este libro no tiene índice.");
    }

    // ---------- tools menu ----------
    private void toolsMenu() {
        new Ui.Menu(this).title(rec.title)
                .add("Buscar en el libro", R.drawable.ic_search, this::searchDialog)
                .add("Índice", R.drawable.ic_list, this::tocDialog)
                .add("Leer en voz alta", R.drawable.ic_volume, this::ttsToggle)
                .add(autoOn ? "Detener desplazamiento automático" : "Desplazamiento automático", R.drawable.ic_timer, () -> { if (autoOn) stopAuto(true); else { autoOn = true; startAuto(); showBars(false); Util.toast(this, "Toca para pausar; ajusta la velocidad en Ajustes"); } })
                .line()
                .add("Exportar resaltados y notas", R.drawable.ic_send, this::exportHighlights)
                .add(rec.finished ? "Marcar como no terminado" : "Marcar como terminado", R.drawable.ic_check, () -> { rec.finished = !rec.finished; saveNow(); Util.toast(this, rec.finished ? "Libro terminado" : "Libro en lectura"); })
                .add("Información del libro", R.drawable.ic_info, this::info)
                .show();
    }

    private void info() {
        String t = "Título: " + rec.title + "\nAutor: " + (rec.author.isEmpty() ? "—" : rec.author) + "\nFormato: " + rec.format + "\nCapítulos: " + book.chapters.size()
                + "\nProgreso: " + Math.round(rec.progress * 100) + " %\nTiempo leído: " + fmtTime(rec.readSeconds) + "\nResaltados: " + marks.highlights.length() + "  ·  Marcadores: " + marks.bookmarks.length()
                + "\nArchivo: " + rec.path;
        new Dlg(this).setTitle("Información").setMessage(t).setPositiveButton("Cerrar", null).show();
    }

    static String fmtTime(long s) { return s >= 3600 ? (s / 3600) + " h " + (s % 3600 / 60) + " min" : (s / 60) + " min"; }

    // ---------- automatic scrolling ----------
    private final Runnable autoTurn = new Runnable() { @Override public void run() { if (autoOn && !ReadPrefs.scrollMode(ReaderActivity.this)) { turn(1); h.postDelayed(this, ReadPrefs.PAGE_SECS[ReadPrefs.speed(ReaderActivity.this)] * 1000L); } } };

    private void startAuto() {
        if (session != null) session.keepAlive(true);
        if (ReadPrefs.scrollMode(this)) eval("__R.auto(" + ReadPrefs.SCROLL_PX[ReadPrefs.speed(this)] + ")", null);
        else { h.removeCallbacks(autoTurn); h.postDelayed(autoTurn, ReadPrefs.PAGE_SECS[ReadPrefs.speed(this)] * 1000L); }
    }

    private void stopAuto(boolean off) {
        h.removeCallbacks(autoTurn);
        if (started) eval("__R.auto(0)", null);
        if (off) { autoOn = false; if (session != null && !ttsOn) session.keepAlive(false); }
    }

    // ---------- reading aloud ----------
    private TextToSpeech tts;
    private boolean ttsReady, ttsOn, ttsWanted;
    private final List<Object[]> ttsItems = new ArrayList<>(); // {page, text, y}
    private int ttsIdx;
    private float ttsRate = 1f;

    private void ttsToggle() {
        if (ttsOn || ttsBarShown()) { ttsStop(); return; }
        showBars(false);
        if (tts == null) {
            tts = new TextToSpeech(this, status -> runOnUiThread(() -> {
                if (status != TextToSpeech.SUCCESS) { Util.toast(this, "Este teléfono no tiene voz de lectura instalada"); tts = null; return; }
                Locale l = Locale.getDefault();
                int r = tts.setLanguage(l);
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) Util.toast(this, "Falta la voz de " + l.getDisplayLanguage() + " en Ajustes de texto a voz");
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) { runOnUiThread(() -> ttsStarted(id)); }
                    @Override public void onDone(String id) { runOnUiThread(() -> ttsDone(id)); }
                    @Override public void onError(String id) { runOnUiThread(() -> { Util.toast(ReaderActivity.this, "Error de la voz"); ttsStop(); }); }
                });
                ttsReady = true;
                ttsLoadList(false);
            }));
        } else ttsLoadList(false);
    }

    private boolean ttsBarShown() { return ttsBar.getVisibility() == View.VISIBLE; }

    private void ttsLoadList(boolean fromStart) {
        if (!ttsReady) { ttsWanted = true; return; }
        eval("__R.tts()", r -> {
            ttsItems.clear();
            try {
                JSONArray a = new JSONArray(r);
                int startIdx = 0;
                boolean scroll = ReadPrefs.scrollMode(this);
                for (int i = 0; i < a.length(); i++) {
                    JSONArray it = a.getJSONArray(i);
                    ttsItems.add(new Object[]{it.getInt(0), it.getString(1), it.getDouble(2)});
                }
                if (!fromStart) {
                    for (int i = 0; i < ttsItems.size(); i++) if ((Integer) ttsItems.get(i)[0] >= curPage) { startIdx = i; break; }
                }
                ttsIdx = startIdx;
            } catch (JSONException e) { return; }
            if (ttsItems.isEmpty()) { chapterEndTts(); return; }
            ttsBar.setVisibility(View.VISIBLE);
            if (session != null) session.keepAlive(true);
            ttsOn = true;
            ttsPlay.setImageResource(R.drawable.ic_pause);
            ttsSpeak();
        });
    }

    private void ttsSpeak() {
        if (tts == null || ttsIdx < 0 || ttsIdx >= ttsItems.size()) return;
        String t = (String) ttsItems.get(ttsIdx)[1];
        tts.setSpeechRate(ttsRate);
        int max = Math.max(500, Math.min(3500, TextToSpeech.getMaxSpeechInputLength() - 100));
        if (t.length() > max) { int cut = t.lastIndexOf(". ", max); t = t.substring(0, cut > 200 ? cut + 1 : max); }
        tts.speak(t, TextToSpeech.QUEUE_FLUSH, null, "u" + ttsIdx);
    }

    private void ttsStarted(String id) {
        if (!ttsOn) return;
        try {
            Object[] it = ttsItems.get(Integer.parseInt(id.substring(1)));
            eval("__R.show(" + it[0] + "," + it[2] + ")", r -> refresh());
        } catch (RuntimeException ignored) { }
    }

    private void ttsDone(String id) {
        if (!ttsOn) return;
        int i;
        try { i = Integer.parseInt(id.substring(1)); } catch (RuntimeException e) { return; }
        if (i != ttsIdx) return;
        ttsIdx++;
        if (ttsIdx < ttsItems.size()) ttsSpeak(); else chapterEndTts();
    }

    private void chapterEndTts() {
        if (chapter + 1 < book.chapters.size()) {
            ttsWanted = true;
            JSONObject st = new JSONObject();
            try { st.put("frac", 0); } catch (JSONException ignored) { }
            load(chapter + 1, st);
        } else { Util.toast(this, "Fin de la lectura en voz alta"); ttsStop(); }
    }

    private void ttsPause() { ttsOn = false; if (tts != null) tts.stop(); ttsPlay.setImageResource(R.drawable.ic_play); }
    private void ttsResume() { ttsOn = true; ttsPlay.setImageResource(R.drawable.ic_pause); ttsSpeak(); }
    private void ttsSkip(int d) { if (ttsItems.isEmpty()) return; ttsIdx = Math.max(0, Math.min(ttsItems.size() - 1, ttsIdx + d)); ttsOn = true; ttsPlay.setImageResource(R.drawable.ic_pause); ttsSpeak(); }
    private void ttsStop() { ttsOn = false; ttsWanted = false; if (tts != null) tts.stop(); ttsBar.setVisibility(View.GONE); if (session != null && !autoOn) session.keepAlive(false); }

    private void ttsSpeedDialog() {
        String[] n = {"0,7×", "0,85×", "1×", "1,2×", "1,5×", "2×"};
        float[] v = {0.7f, 0.85f, 1f, 1.2f, 1.5f, 2f};
        new Dlg(this).setTitle("Velocidad de la voz").setItems(n, (d, i) -> { ttsRate = v[i]; if (ttsOn) ttsSpeak(); }).show();
    }

    private void speakText(String t) {
        if (tts == null) { ttsToggle(); return; }
        ttsItems.clear();
        ttsItems.add(new Object[]{curPage, t, 0.0});
        ttsIdx = 0; ttsOn = true;
        ttsBar.setVisibility(View.VISIBLE);
        ttsSpeak();
    }

    // ---------- settings ----------
    private void applyCfg(boolean repaint) {
        if (repaint) { paintTheme(); applyWindow(); }
        if (started) eval("__R.apply(" + cfg() + ",true)", r -> refresh());
    }

    private View row(String label, View control) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(0, dp(8), 0, dp(2));
        r.addView(Ui.text(this, label, 12, 0xFF999999, Gravity.START));
        r.addView(control);
        return r;
    }

    private HorizontalScrollView chips(String[] names, int sel, Pick pick) {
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
                pick.pick(k);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(8);
            l.addView(tv[i], lp);
        }
        sv.addView(l);
        return sv;
    }

    private View slider(int min, int max, int cur, String unit, Pick onSet) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        SeekBar s = new SeekBar(this);
        s.setMax(max - min);
        s.setProgress(cur - min);
        TextView v = Ui.text(this, (cur) + unit, 13, Look.text(), Gravity.END);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean u) { v.setText((p + min) + unit); }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { onSet.pick(b.getProgress() + min); }
        });
        l.addView(s, new LinearLayout.LayoutParams(0, dp(36), 1));
        l.addView(v, dp(64), -2);
        return l;
    }

    private Switch toggle(String label, boolean on, java.util.function.Consumer<Boolean> set) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setTextColor(Look.text());
        s.setChecked(on);
        s.setPadding(0, dp(6), 0, dp(6));
        s.setOnCheckedChangeListener((b, v) -> set.accept(v));
        return s;
    }

    private void settingsDialog() {
        showBars(false);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(20), 0, dp(20), 0);
        ScrollView sv = new ScrollView(this);
        sv.addView(l);
        android.content.SharedPreferences.Editor[] e = {null};
        l.addView(row("Tema", chips(ReadPrefs.THEMES, ReadPrefs.theme(this), i -> {
            if (i == 4) { customBackground(); return; }
            ReadPrefs.p(this).edit().putInt("theme", i).apply(); applyCfg(true);
        })));
        l.addView(row("Tipo de letra", chips(ReadPrefs.FONTS, ReadPrefs.font(this), i -> { ReadPrefs.p(this).edit().putInt("font", i).apply(); applyCfg(false); })));
        l.addView(row("Tamaño de letra", slider(10, 40, ReadPrefs.size(this), " px", v -> { ReadPrefs.p(this).edit().putInt("size", v).apply(); applyCfg(false); })));
        l.addView(row("Espaciado entre líneas", slider(10, 24, ReadPrefs.lineHeight(this), " /10", v -> { ReadPrefs.p(this).edit().putInt("lh", v).apply(); applyCfg(false); })));
        l.addView(row("Espacio entre párrafos", slider(0, 20, ReadPrefs.para(this), " /10", v -> { ReadPrefs.p(this).edit().putInt("para", v).apply(); applyCfg(false); })));
        l.addView(row("Margen lateral", slider(4, 70, ReadPrefs.hMargin(this), " px", v -> { ReadPrefs.p(this).edit().putInt("mh", v).apply(); applyCfg(false); })));
        l.addView(row("Margen superior e inferior", slider(4, 80, ReadPrefs.vMargin(this), " px", v -> { ReadPrefs.p(this).edit().putInt("mv", v).apply(); applyCfg(false); })));
        l.addView(toggle("Justificar texto", ReadPrefs.justify(this), v -> { ReadPrefs.p(this).edit().putBoolean("justify", v).apply(); applyCfg(false); }));
        l.addView(row("Lectura", chips(new String[]{"Páginas", "Desplazamiento"}, ReadPrefs.scrollMode(this) ? 1 : 0, i -> { ReadPrefs.p(this).edit().putBoolean("scroll", i == 1).apply(); stopAuto(true); applyCfg(false); })));
        l.addView(row("Animación al pasar página", chips(ReadPrefs.ANIMS, ReadPrefs.anim(this), i -> { ReadPrefs.p(this).edit().putInt("anim", i).apply(); applyCfg(false); })));
        int br = ReadPrefs.brightness(this);
        l.addView(toggle("Brillo del sistema", br < 0, v -> { ReadPrefs.p(this).edit().putInt("brightness", v ? -1 : 60).apply(); applyWindow(); }));
        l.addView(row("Brillo de la lectura", slider(2, 100, br < 0 ? 60 : br, " %", v -> { ReadPrefs.p(this).edit().putInt("brightness", v).apply(); applyWindow(); })));
        l.addView(row("Orientación", chips(new String[]{"Automática", "Vertical", "Horizontal"}, ReadPrefs.orient(this), i -> { ReadPrefs.p(this).edit().putInt("orient", i).apply(); applyWindow(); })));
        l.addView(row("Velocidad del desplazamiento automático", chips(ReadPrefs.SPEED_NAMES, ReadPrefs.speed(this), i -> { ReadPrefs.p(this).edit().putInt("speed", i).apply(); if (autoOn) startAuto(); })));
        l.addView(toggle("Pasar página con las teclas de volumen", ReadPrefs.volumeKeys(this), v -> ReadPrefs.p(this).edit().putBoolean("volkeys", v).apply()));
        new Dlg(this).setTitle("Ajustes de lectura").setView(sv).setPositiveButton("Listo", null).show();
    }

    private void customBackground() {
        int[] cols = {0xFF263238, 0xFF1B2A1F, 0xFF2B2140, 0xFF3E2723, 0xFFFFF8E1, 0xFFE3F2FD, 0xFFE8F5E9, 0xFFFCE4EC};
        String[] names = {"Pizarra", "Bosque", "Noche morada", "Café", "Crema", "Cielo", "Menta", "Rosa", "Color exacto…", "Imagen de la galería…", "Quitar imagen"};
        new Dlg(this).setTitle("Fondo personalizado").setItems(names, (d, i) -> {
            android.content.SharedPreferences.Editor ed = ReadPrefs.p(this).edit().putInt("theme", 4);
            if (i < cols.length) {
                int c = cols[i];
                boolean dark = ((c >> 16 & 255) * 3 + (c >> 8 & 255) * 6 + (c & 255)) / 10 < 128;
                ed.putInt("customBg", c).putInt("customFg", dark ? 0xFFECEFF1 : 0xFF2B2B2B).putString("bgImage", "").apply();
                applyCfg(true);
            } else if (i == 8) {
                ed.apply();
                EditText in = new EditText(this);
                in.setHint("#RRGGBB");
                in.setTextColor(Look.text());
                in.setSingleLine();
                new Dlg(this).setTitle("Color del fondo").setView(in).setPositiveButton("Aplicar", (d2, w) -> {
                    try {
                        int c = Color.parseColor(in.getText().toString().trim().startsWith("#") ? in.getText().toString().trim() : "#" + in.getText().toString().trim());
                        boolean dark = ((c >> 16 & 255) * 3 + (c >> 8 & 255) * 6 + (c & 255)) / 10 < 128;
                        ReadPrefs.p(this).edit().putInt("customBg", c | 0xFF000000).putInt("customFg", dark ? 0xFFECEFF1 : 0xFF2B2B2B).putString("bgImage", "").apply();
                        applyCfg(true);
                    } catch (IllegalArgumentException x) { Util.toast(this, "Color no válido"); }
                }).setNegativeButton("Cancelar", null).show();
            } else if (i == 9) {
                ed.apply();
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), PICK_BG);
            } else { ed.putString("bgImage", "").apply(); applyCfg(true); }
        }).show();
    }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        if (req != PICK_BG || res != RESULT_OK || d == null || d.getData() == null) return;
        Uri u = d.getData();
        new Thread(() -> {
            try {
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                try (InputStream in = getContentResolver().openInputStream(u)) { android.graphics.BitmapFactory.decodeStream(in, null, o); }
                int s = 1;
                while (o.outWidth / (s * 2) >= 1400) s *= 2;
                o = new android.graphics.BitmapFactory.Options();
                o.inSampleSize = s;
                android.graphics.Bitmap bmp;
                try (InputStream in = getContentResolver().openInputStream(u)) { bmp = android.graphics.BitmapFactory.decodeStream(in, null, o); }
                if (bmp == null) throw new IOException();
                File f = new File(ReadLib.home(), "background.jpg");
                try (OutputStream os = new FileOutputStream(f)) { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, os); }
                // pick the text color from the picture's average brightness
                android.graphics.Bitmap one = android.graphics.Bitmap.createScaledBitmap(bmp, 1, 1, true);
                int c = one.getPixel(0, 0);
                boolean dark = ((c >> 16 & 255) * 3 + (c >> 8 & 255) * 6 + (c & 255)) / 10 < 128;
                ReadPrefs.p(this).edit().putInt("theme", 4).putString("bgImage", f.getPath()).putInt("customBg", c | 0xFF000000).putInt("customFg", dark ? 0xFFFFFFFF : 0xFF111111).putLong("bgStamp", System.currentTimeMillis()).apply();
                runOnUiThread(() -> applyCfg(true));
            } catch (IOException | RuntimeException e) { runOnUiThread(() -> Util.toast(this, "No se pudo usar esa imagen")); }
        }).start();
    }
}
