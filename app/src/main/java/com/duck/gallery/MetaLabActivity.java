package com.duck.gallery;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.io.*;
import java.util.*;

/** Privacy lab: analysis, map, editor, profiles, comparison, mass cleaning, traces, history and rules. */
public class MetaLabActivity extends Activity {
    private static final int PICK = 71;
    private LinearLayout body;
    private ScrollView scroll;
    private final ArrayDeque<Runnable> back = new ArrayDeque<>();
    private File current;
    private MetaScan.Result currentScan;

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        MetaLab.init();
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        page.setBackgroundColor(Look.background());
        LinearLayout hd = new LinearLayout(this);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), 0);
        hd.addView(Ui.icon(this, R.drawable.ic_menu, this::drawer), Ui.dp(this, 48), Ui.dp(this, 48));
        TextView ht = Ui.text(this, "Privacidad", 20, Look.text(), Gravity.START);
        ht.setTypeface(Typeface.DEFAULT_BOLD);
        ht.setPadding(Ui.dp(this, 6), 0, 0, 0);
        hd.addView(ht);
        page.addView(hd);
        scroll = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 18);
        body.setPadding(p, p, p, p * 2);
        scroll.addView(body, -1, -2);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(page);
        String path = getIntent().getStringExtra("path");
        if (path != null && new File(path).isFile()) analyze(new File(path)); else home();
    }

    // ---------- navigation ----------
    private void go(Runnable screen) { back.push(screen); body.removeAllViews(); screen.run(); scroll.scrollTo(0, 0); }

    private final SideDrawer drawer = new SideDrawer(this);

    private void pickFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
        startActivityForResult(i, PICK);
    }

    private void drawer() {
        drawer.open("Privacidad", d -> {
            d.entry(R.drawable.ic_info, "Inicio", false, () -> { back.clear(); home(); });
            d.section("Analizar y limpiar");
            d.entry(R.drawable.ic_photos, "Analizar una foto o video", false, this::pickFile);
            d.entry(R.drawable.ic_archive, "Limpieza masiva", false, () -> go(this::batchScreen));
            d.entry(R.drawable.ic_search, "Detector de rastros", false, () -> go(this::tracesScreen));
            d.section("Control");
            d.entry(R.drawable.ic_tune, "Automatización", false, () -> go(this::rulesScreen));
            d.entry(R.drawable.ic_history, "Historial", false, () -> go(this::historyScreen));
        });
    }

    @Override public void onBackPressed() {
        if (drawer.isOpen()) { drawer.close(); return; }
        if (back.size() > 1) { back.pop(); Runnable r = back.pop(); go(r); } else finish();
    }

    // ---------- small widgets ----------
    private TextView title(String s) {
        TextView t = Ui.text(this, s, 24, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 6));
        return t;
    }
    private TextView sub(String s) { TextView t = Ui.text(this, s, 13, 0xFF999999, Gravity.START); t.setPadding(0, 0, 0, Ui.dp(this, 10)); return t; }
    private TextView head(String s) {
        TextView t = Ui.text(this, s, 15, Ui.BLUE, Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 6));
        return t;
    }
    private LinearLayout box() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Ui.round(this, Look.card(), 18));
        int d = Ui.dp(this, 14);
        l.setPadding(d, d, d, d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = Ui.dp(this, 8);
        l.setLayoutParams(lp);
        return l;
    }
    private void add(View v) {
        if (v.getLayoutParams() == null) { LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = Ui.dp(this, 8); v.setLayoutParams(lp); }
        body.addView(v);
    }
    private TextView button(String s, boolean main, Runnable r) {
        TextView t = Ui.text(this, s, 15, main ? Color.WHITE : Look.text(), Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setBackground(Ui.round(this, main ? Ui.BLUE : Look.card(), 24));
        t.setOnClickListener(v -> r.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 48));
        lp.bottomMargin = Ui.dp(this, 8);
        t.setLayoutParams(lp);
        return t;
    }
    private TextView line(String k, String v, int color) {
        TextView t = Ui.text(this, k + (v.isEmpty() ? "" : ": " + v), 13, color, Gravity.START);
        t.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 3));
        t.setTextIsSelectable(true);
        return t;
    }
    private View topBar(String t) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.addView(Ui.icon(this, R.drawable.ic_restore, this::onBackPressed), Ui.dp(this, 48), Ui.dp(this, 48));
        TextView x = Ui.text(this, t, 13, 0xFF999999, Gravity.START);
        l.addView(x);
        return l;
    }
    private static String size(long n) { return n >= 1 << 20 ? String.format(Locale.US, "%.1f MB", n / 1048576.0) : Math.max(1, n / 1024) + " KB"; }

    // ---------- home ----------
    private void home() { go(this::homeScreen); }

    private void homeScreen() {
        add(title("Laboratorio de privacidad"));
        add(sub("Todo se analiza en tu teléfono, sin Internet. Los originales nunca se modifican sin que lo confirmes."));
        List<MetaLab.Entry> h = MetaLab.history();
        int an = 0, cl = 0, rem = 0, er = 0;
        for (MetaLab.Entry e : h) { if (e.op.equals("Análisis")) an++; else if (!e.op.equals("Edición")) cl++; rem += e.removed; if (!e.error.isEmpty()) er++; }
        LinearLayout st = box();
        st.addView(Ui.text(this, "Tu actividad", 14, 0xFF999999, Gravity.START));
        int[] vals = {an, cl, rem, er};
        String[] names = {"Analizados", "Limpiados", "Datos quitados", "Errores"};
        int max = 1;
        for (int v : vals) max = Math.max(max, v);
        for (int i = 0; i < 4; i++) st.addView(bar(names[i], vals[i], max, i == 3 ? 0xFFEF5A6F : Ui.BLUE));
        add(st);
        add(button("Analizar una foto o video", true, () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
            startActivityForResult(i, PICK);
        }));
        add(button("Limpieza masiva", false, () -> go(this::batchScreen)));
        add(button("Detector de rastros", false, () -> go(this::tracesScreen)));
        add(button("Automatización", false, () -> go(this::rulesScreen)));
        add(button("Historial", false, () -> go(this::historyScreen)));
    }

    private View bar(String name, int v, int max, int color) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        TextView n = Ui.text(this, name, 12, Look.text(), Gravity.START);
        r.addView(n, Ui.dp(this, 104), -2);
        View b = new View(this);
        b.setBackground(Ui.round(this, color, 6));
        FrameLayout f = new FrameLayout(this);
        f.addView(b, new FrameLayout.LayoutParams(Math.max(Ui.dp(this, 4), (int) (Ui.dp(this, 150) * (v / (float) max))), Ui.dp(this, 12)));
        r.addView(f, new LinearLayout.LayoutParams(0, -2, 1));
        r.addView(Ui.text(this, String.valueOf(v), 12, Look.text(), Gravity.END), Ui.dp(this, 36), -2);
        return r;
    }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        if (req != PICK || res != RESULT_OK || d == null || d.getData() == null) return;
        Uri u = d.getData();
        new Thread(() -> {
            try {
                String name = "archivo";
                try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                    if (c != null && c.moveToFirst()) name = c.getString(0);
                }
                File dir = new File(getCacheDir(), "lab");
                dir.mkdirs();
                File[] old = dir.listFiles();
                if (old != null) for (File f : old) f.delete();
                File out = Util.unique(dir, name.replace('/', '_'));
                try (InputStream in = getContentResolver().openInputStream(u); OutputStream o = new FileOutputStream(out)) {
                    byte[] buf = new byte[1 << 16];
                    for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
                }
                runOnUiThread(() -> analyze(out));
            } catch (IOException | RuntimeException e) { runOnUiThread(() -> Util.toast(this, "No se pudo abrir el archivo")); }
        }).start();
    }

    // ---------- analysis ----------
    private void analyze(File f) {
        current = f;
        currentScan = null;
        go(() -> {
            add(topBar("Análisis"));
            LinearLayout scanning = box();
            scanning.setGravity(Gravity.CENTER);
            TextView t = Ui.text(this, "Analizando " + f.getName() + "…", 15, Look.text(), Gravity.CENTER);
            scanning.addView(t);
            View lineV = new View(this);
            lineV.setBackground(Ui.round(this, Ui.BLUE, 3));
            scanning.addView(lineV, new LinearLayout.LayoutParams(Ui.dp(this, 60), Ui.dp(this, 4)));
            ValueAnimator va = ValueAnimator.ofFloat(0, 1);
            va.setDuration(900);
            va.setRepeatCount(ValueAnimator.INFINITE);
            va.setRepeatMode(ValueAnimator.REVERSE);
            va.addUpdateListener(a -> lineV.setTranslationX((float) a.getAnimatedValue() * Ui.dp(this, 180)));
            va.start();
            add(scanning);
            new Thread(() -> {
                try {
                    MetaScan.Result r = MetaScan.scan(f);
                    MetaLab.log("Análisis", f, r.format, 0, "", "");
                    runOnUiThread(() -> { va.cancel(); currentScan = r; if (current == f) { body.removeAllViews(); analysisView(f, r); } });
                } catch (IOException | RuntimeException e) {
                    MetaLab.log("Análisis", f, "", 0, "", String.valueOf(e.getMessage()));
                    runOnUiThread(() -> { va.cancel(); body.removeAllViews(); add(topBar("Análisis")); add(sub("No se pudo analizar: " + e.getMessage())); });
                }
            }).start();
        });
    }

    private void analysisView(File f, MetaScan.Result r) {
        add(topBar("Análisis"));
        LinearLayout head = box();
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView im = new ImageView(this);
        im.setScaleType(ImageView.ScaleType.CENTER_CROP);
        im.setClipToOutline(true);
        im.setBackground(Ui.round(this, Look.popup(), 14));
        Thumbs.load(im, f, f.lastModified(), Ui.dp(this, 200));
        head.addView(im, Ui.dp(this, 84), Ui.dp(this, 84));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(Ui.dp(this, 14), 0, 0, 0);
        TextView n = Ui.text(this, f.getName(), 15, Look.text(), Gravity.START);
        n.setTypeface(Typeface.DEFAULT_BOLD);
        n.setMaxLines(2);
        tx.addView(n);
        tx.addView(Ui.text(this, r.format + " · " + size(r.size) + (r.width > 0 ? " · " + r.width + "×" + r.height : ""), 12, 0xFF999999, Gravity.START));
        head.addView(tx, new LinearLayout.LayoutParams(0, -2, 1));
        add(head);

        int ident = r.identifiable();
        LinearLayout ind = box();
        TextView verdict = Ui.text(this, ident == 0 ? "No se encontraron datos que te identifiquen" : ident + (ident == 1 ? " dato que podría identificarte" : " datos que podrían identificarte"),
                16, ident == 0 ? 0xFF4CBB50 : r.hasGps() ? 0xFFEF5A6F : 0xFFF07427, Gravity.START);
        verdict.setTypeface(Typeface.DEFAULT_BOLD);
        ind.addView(verdict);
        ind.addView(sub(r.hasGps() ? "Esta pista revela dónde estabas." : "Sin ubicación GPS."));
        int max = 1;
        for (String c : MetaScan.ORDER) max = Math.max(max, r.count(c));
        for (String c : MetaScan.ORDER) if (r.count(c) > 0) ind.addView(bar(c, r.count(c), max, c.equals(MetaScan.C_LOC) ? 0xFFEF5A6F : Ui.BLUE));
        add(ind);

        if (r.hasGps()) add(button("Ver mapa de privacidad", false, () -> go(() -> mapScreen(r))));
        add(button("Limpiar metadatos…", true, () -> chooseProfile(f, r)));
        if (MetaScan.kind(f).equals("jpeg") || r.format.startsWith("JPEG")) add(button("Editar metadatos", false, () -> go(() -> editScreen(f, r))));

        add(head("Detalle por categoría"));
        for (String cat : MetaScan.ORDER) {
            List<MetaScan.Item> items = new ArrayList<>();
            for (MetaScan.Item i : r.items) if (i.cat.equals(cat)) items.add(i);
            if (items.isEmpty()) continue;
            LinearLayout sec = box();
            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setVisibility(cat.equals(MetaScan.C_LOC) ? View.VISIBLE : View.GONE);
            for (MetaScan.Item i : items) content.addView(line(i.key, i.value, i.risk == MetaScan.LOC ? 0xFFEF5A6F : i.risk == MetaScan.IDENT ? 0xFFF07427 : Look.text()));
            TextView hd = Ui.text(this, (content.getVisibility() == View.VISIBLE ? "▾  " : "▸  ") + cat + " (" + items.size() + ")", 15, Look.text(), Gravity.START);
            hd.setTypeface(Typeface.DEFAULT_BOLD);
            hd.setOnClickListener(v -> {
                boolean open = content.getVisibility() != View.VISIBLE;
                content.setVisibility(open ? View.VISIBLE : View.GONE);
                hd.setText((open ? "▾  " : "▸  ") + cat + " (" + items.size() + ")");
            });
            sec.addView(hd);
            sec.addView(content);
            add(sec);
        }
        if (!r.notes.isEmpty()) {
            LinearLayout nb = box();
            nb.addView(Ui.text(this, "Notas técnicas", 14, 0xFF999999, Gravity.START));
            for (String s : r.notes) nb.addView(line(s, "", Look.text()));
            add(nb);
        }
        add(sub("Los metadatos son datos escondidos dentro del archivo. Lo que se ve en la imagen (rostros, carteles, paisaje) no es metadato y no se modifica."));
    }

    // ---------- map ----------
    private void mapScreen(MetaScan.Result r) {
        add(topBar("Mapa de privacidad"));
        add(title("Ubicación guardada"));
        add(sub("Dibujado en tu teléfono: no se envía nada a Internet."));
        final double lat = r.lat, lon = r.lon;
        View map = new View(this) {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                int w = getWidth(), h = getHeight();
                p.setStyle(Paint.Style.FILL);
                p.setColor(Look.card());
                c.drawRect(0, 0, w, h, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1);
                p.setColor(0x33888888);
                for (int i = 1; i < 12; i++) c.drawLine(w * i / 12f, 0, w * i / 12f, h, p);
                for (int i = 1; i < 6; i++) c.drawLine(0, h * i / 6f, w, h * i / 6f, p);
                p.setColor(0x99888888);
                p.setStrokeWidth(2);
                c.drawLine(0, h / 2f, w, h / 2f, p);
                c.drawLine(w / 2f, 0, w / 2f, h, p);
                float x = (float) ((lon + 180) / 360 * w), y = (float) ((90 - lat) / 180 * h);
                p.setStyle(Paint.Style.FILL);
                p.setColor(0x44EF5A6F);
                c.drawCircle(x, y, Ui.dp(getContext(), 22), p);
                p.setColor(0xFFEF5A6F);
                c.drawCircle(x, y, Ui.dp(getContext(), 7), p);
                p.setColor(0xFF999999);
                p.setTextSize(Ui.dp(getContext(), 10));
                c.drawText("Ecuador", Ui.dp(getContext(), 6), h / 2f - Ui.dp(getContext(), 4), p);
                c.drawText("Meridiano 0", w / 2f + Ui.dp(getContext(), 4), Ui.dp(getContext(), 14), p);
            }
        };
        map.setClipToOutline(true);
        map.setBackground(Ui.round(this, Look.card(), 18));
        add(map);
        map.setLayoutParams(new LinearLayout.LayoutParams(-1, Ui.dp(this, 200)));
        LinearLayout info = box();
        info.addView(line("Latitud", String.format(Locale.US, "%.6f° %s", Math.abs(lat), lat >= 0 ? "N" : "S"), Look.text()));
        info.addView(line("Longitud", String.format(Locale.US, "%.6f° %s", Math.abs(lon), lon >= 0 ? "E" : "O"), Look.text()));
        info.addView(line("Precisión", "unos pocos metros: bastaría para ubicar la casa o el lugar exacto", Look.text()));
        add(info);
        LinearLayout ex = box();
        ex.addView(Ui.text(this, "Qué se expone al compartir el original", 14, 0xFF999999, Gravity.START));
        ex.addView(line("• El punto exacto donde se tomó", "", 0xFFEF5A6F));
        ex.addView(line("• Cualquiera con la foto puede pegarlo en un mapa", "", 0xFFEF5A6F));
        ex.addView(line("• Con varias fotos se deduce tu rutina y tu casa", "", 0xFFEF5A6F));
        for (MetaScan.Item i : r.items) if (i.cat.equals(MetaScan.C_LOC) && (i.key.startsWith("XMP") || i.key.startsWith("IPTC")))
            ex.addView(line("• " + i.key, i.value, 0xFFEF5A6F));
        add(ex);
        add(button("Quitar coordenadas (crear copia)", true, () -> cleanWith(current, MetaClean.custom(MetaClean.LOC | MetaClean.SERIAL), 3)));
        add(button("Abrir en una app de mapas (sale de Archivitos)", false, () -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(String.format(Locale.US, "geo:%f,%f?q=%f,%f", lat, lon, lat, lon)))); }
            catch (RuntimeException e) { Util.toast(this, "No hay una app de mapas"); }
        }));
    }

    // ---------- profiles and cleaning ----------
    private void chooseProfile(File f, MetaScan.Result r) {
        String[] names = {"Básica", "Profunda", "Extrema", "Personalizada"};
        CharSequence[] items = new CharSequence[4];
        MetaClean.Profile[] ps = {MetaClean.BASIC, MetaClean.DEEP, MetaClean.EXTREME, MetaClean.custom(0)};
        for (int i = 0; i < 4; i++) items[i] = names[i] + (i == 3 ? "\nElige qué quitar" : "\n" + ps[i].info);
        new Dlg(this).setTitle("Perfil de limpieza").setSingleChoiceItems(items, MetaLab.lastProfile(this), (d, w) -> {
            d.dismiss();
            if (w == 3) customDialog(f); else cleanWith(f, ps[w], w);
        }).setNegativeButton("Cancelar", null).show();
    }

    private void customDialog(File f) {
        String[] n = {"Ubicación", "Cámara y dispositivo", "Fechas", "Autor, derechos y comentarios", "Programas de edición", "XMP, IPTC, miniaturas y datos ocultos", "Números de serie", "Perfil de color"};
        int[] fl = {MetaClean.LOC, MetaClean.DEV, MetaClean.DATE, MetaClean.AUTH, MetaClean.SOFT, MetaClean.HID, MetaClean.SERIAL, MetaClean.ICC};
        int start = MetaLab.lastFlags(this);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        CheckBox[] cb = new CheckBox[n.length];
        for (int i = 0; i < n.length; i++) {
            cb[i] = new CheckBox(this);
            cb[i].setText(n[i]);
            cb[i].setTextColor(Look.text());
            cb[i].setChecked((start & fl[i]) != 0);
            l.addView(cb[i]);
        }
        new Dlg(this).setTitle("Limpieza personalizada").setView(l).setPositiveButton("Limpiar", (d, w) -> {
            int flags = 0;
            for (int i = 0; i < n.length; i++) if (cb[i].isChecked()) flags |= fl[i];
            if (flags == 0) { Util.toast(this, "Elige al menos una opción"); return; }
            cleanWith(f, MetaClean.custom(flags), 3);
        }).setNegativeButton("Cancelar", null).show();
    }

    private void cleanWith(File f, MetaClean.Profile p, int idx) {
        MetaLab.remember(this, idx, p.flags);
        final MetaClean.Outcome[] res = new MetaClean.Outcome[1];
        Work.run(this, "Limpiando…", pr -> {
            pr.step(0, 1, f.getName());
            try { res[0] = MetaClean.clean(f, MetaLab.outDir(), p); }
            catch (IOException e) { MetaLab.log("Limpieza " + p.name, f, "", 0, "", e.getMessage()); throw e; }
            MetaLab.log("Limpieza " + p.name, f, res[0].before.format, res[0].removed.size(), res[0].verifyMessage, "");
            Util.scan(this, res[0].out);
        }, err -> {
            if (err == null && res[0] != null) go(() -> compareScreen(f, res[0]));
            else if (!(err instanceof Archives.Cancelled)) Work.say(this, "No se pudo limpiar", Work.message(err));
        });
    }

    private void compareScreen(File orig, MetaClean.Outcome o) {
        add(topBar("Comparador"));
        add(title("Antes y después"));
        LinearLayout top = box();
        TextView pc = Ui.text(this, o.reduction < 0 ? "Sin datos identificables" : o.reduction + "% menos información identificable", 18, o.after.identifiable() == 0 ? 0xFF4CBB50 : 0xFFF07427, Gravity.START);
        pc.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(pc);
        top.addView(line("Perfil", o.profile.name, Look.text()));
        top.addView(line("Datos identificables", o.before.identifiable() + " → " + o.after.identifiable(), Look.text()));
        top.addView(line("Tamaño", size(o.before.size) + " → " + size(o.after.size), Look.text()));
        top.addView(line("Verificación", (o.verified ? "✔ " : "✘ ") + o.verifyMessage, o.verified ? 0xFF4CBB50 : 0xFFEF5A6F));
        top.addView(line("Copia guardada", o.out.getPath().replace(Util.ROOT.getPath(), ""), Look.text()));
        add(top);
        group("Quitado", o.removed, 0xFF4CBB50);
        group("Modificado", o.changed, 0xFF4A9BFF);
        group("Conservado", o.kept, 0xFF999999);
        group("No se pudo quitar", o.remaining, 0xFFEF5A6F);
        if (!o.actions.isEmpty() || !o.limits.isEmpty()) {
            LinearLayout nb = box();
            nb.addView(Ui.text(this, "Detalles y límites", 14, 0xFF999999, Gravity.START));
            for (String s : o.limits) nb.addView(line("• " + s, "", Look.text()));
            add(nb);
        }
        add(sub(o.after.identifiable() == 0 ? "No quedaron rastros identificables que el laboratorio pueda leer. Esto no es una garantía de anonimato total." : "Quedaron rastros: no se puede asegurar anonimato."));
        add(button("Enviar la copia limpia", true, () -> Shares.send(this, Collections.singletonList(o.out))));
        if (orig.getParentFile() != null && !orig.getPath().startsWith(getCacheDir().getPath()))
            add(button("Reemplazar el original con la copia…", false, () -> Util.confirm(this, "¿Reemplazar el original? Se perderán sus metadatos para siempre.", () -> {
                File tmp = new File(orig.getPath() + ".lab");
                if (orig.renameTo(tmp)) {
                    try (InputStream in = new FileInputStream(o.out); OutputStream os = new FileOutputStream(orig)) {
                        byte[] b = new byte[1 << 16];
                        for (int n; (n = in.read(b)) > 0; ) os.write(b, 0, n);
                        tmp.delete();
                        Util.scan(this, orig);
                        Util.toast(this, "Original reemplazado");
                    } catch (IOException e) { orig.delete(); tmp.renameTo(orig); Util.toast(this, "No se pudo reemplazar; el original sigue igual"); }
                } else Util.toast(this, "No se pudo reemplazar");
            })));
    }

    private void group(String name, List<MetaScan.Item> l, int color) {
        if (l.isEmpty()) return;
        LinearLayout b = box();
        TextView h = Ui.text(this, name + " (" + l.size() + ")", 15, color, Gravity.START);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        b.addView(h);
        for (MetaScan.Item i : l) b.addView(line(i.key, i.value, Look.text()));
        add(b);
    }

    // ---------- editor ----------
    private void editScreen(File f, MetaScan.Result r) {
        add(topBar("Editor"));
        add(title("Editar metadatos"));
        add(sub("Crea una copia con los cambios. Campo vacío = borrar. Palabras clave y XMP no se editan; si el formato no los admite se dice aquí."));
        String[][] fields = {{"description", "Descripción"}, {"artist", "Autor"}, {"copyright", "Derechos de autor"}, {"make", "Marca de cámara"}, {"model", "Modelo de cámara"},
                {"software", "Programa"}, {"comment", "Comentario"}, {"date", "Fecha y hora (AAAA:MM:DD HH:MM:SS)"}};
        Map<String, String> cur = new HashMap<>();
        for (MetaScan.Item i : r.items) {
            switch (i.key) {
                case "ImageDescription": cur.put("description", i.value); break;
                case "Artist": cur.put("artist", i.value); break;
                case "Copyright": cur.put("copyright", i.value); break;
                case "Make": cur.put("make", i.value); break;
                case "Model": cur.put("model", i.value); break;
                case "Software": cur.put("software", i.value); break;
                case "UserComment": cur.put("comment", i.value); break;
                case "DateTimeOriginal": cur.put("date", i.value); break;
                default: break;
            }
        }
        Map<String, EditText> et = new LinkedHashMap<>();
        for (String[] fl : fields) {
            TextView l = Ui.text(this, fl[1], 12, 0xFF999999, Gravity.START);
            add(l);
            EditText e = new EditText(this);
            e.setTextColor(Look.text());
            e.setSingleLine();
            e.setText(cur.get(fl[0]) == null ? "" : cur.get(fl[0]));
            e.setTag(cur.get(fl[0]) == null ? "" : cur.get(fl[0]));
            et.put(fl[0], e);
            add(e);
        }
        TextView gl = Ui.text(this, "GPS (latitud, longitud en grados decimales; vacío = sin cambios)", 12, 0xFF999999, Gravity.START);
        add(gl);
        EditText la = new EditText(this), lo = new EditText(this);
        for (EditText e : new EditText[]{la, lo}) { e.setTextColor(Look.text()); e.setSingleLine(); e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED); }
        la.setHint("Latitud");
        lo.setHint("Longitud");
        add(la);
        add(lo);
        CheckBox noGps = new CheckBox(this);
        noGps.setText("Quitar GPS");
        noGps.setTextColor(Look.text());
        noGps.setChecked(false);
        add(noGps);
        add(button("Guardar como copia", true, () -> {
            MetaClean.Edits ed = new MetaClean.Edits();
            for (Map.Entry<String, EditText> en : et.entrySet()) {
                String v = en.getValue().getText().toString().trim();
                if (!v.equals(en.getValue().getTag())) ed.text.put(en.getKey(), v);
            }
            if (noGps.isChecked()) ed.clearGps = true;
            else if (!la.getText().toString().isEmpty() || !lo.getText().toString().isEmpty()) {
                try {
                    ed.lat = Double.parseDouble(la.getText().toString());
                    ed.lon = Double.parseDouble(lo.getText().toString());
                    if (Math.abs(ed.lat) > 90 || Math.abs(ed.lon) > 180) throw new NumberFormatException();
                } catch (NumberFormatException x) { Util.toast(this, "Coordenadas no válidas"); return; }
            }
            if (ed.text.isEmpty() && !ed.clearGps && ed.lat == null) { Util.toast(this, "No cambiaste nada"); return; }
            File out = Util.unique(MetaLab.outDir(), f.getName());
            MetaLab.outDir().mkdirs();
            try {
                MetaClean.edit(f, out, ed);
                MetaScan.Result chk = MetaScan.scan(out);
                MetaLab.log("Edición", f, chk.format, 0, "Estructura comprobada", "");
                Util.scan(this, out);
                Util.toast(this, "Copia guardada en Copias limpias");
                analyze(out);
            } catch (IOException | RuntimeException e) {
                out.delete();
                MetaLab.log("Edición", f, "", 0, "", String.valueOf(e.getMessage()));
                Work.say(this, "No se pudo editar", String.valueOf(e.getMessage()));
            }
        }));
        add(sub("Al editar se quitan la miniatura incrustada y las notas privadas del fabricante (MakerNote), porque podrían contradecir los cambios."));
    }

    // ---------- batch ----------
    private int scope = 0, fmt = 0, age = 0, minItems = 0, prof = 1;
    private File scopeFolder;

    private void batchScreen() {
        add(topBar("Limpieza masiva"));
        add(title("Limpieza masiva"));
        add(sub("Crea copias limpias en Pictures/Copias limpias. No toca los originales."));
        String[] sc = {"Todas las fotos", "Todos los videos", "Un álbum o carpeta"};
        String[] fm = {"Cualquier formato", "JPEG", "PNG", "WebP", "GIF"};
        String[] ag = {"Cualquier fecha", "Últimos 7 días", "Últimos 30 días", "Último año"};
        String[] mi = {"Cualquier cantidad de metadatos", "Con 1 o más datos identificables", "Con 3 o más", "Con 6 o más"};
        String[] pr = {"Básica", "Profunda", "Personalizada (último ajuste)"};
        add(choice("Qué limpiar", sc[scope] + (scope == 2 && scopeFolder != null ? ": " + scopeFolder.getName() : ""), () -> new Dlg(this).setTitle("Qué limpiar").setItems(sc, (d, w) -> {
            scope = w;
            if (w == 2) MovePicker.pick(this, "Elige el álbum o carpeta", folder -> { scopeFolder = folder; refresh(this::batchScreen); });
            else refresh(this::batchScreen);
        }).show()));
        add(choice("Formato", fm[fmt], () -> new Dlg(this).setTitle("Formato").setItems(fm, (d, w) -> { fmt = w; refresh(this::batchScreen); }).show()));
        add(choice("Fecha", ag[age], () -> new Dlg(this).setTitle("Fecha").setItems(ag, (d, w) -> { age = w; refresh(this::batchScreen); }).show()));
        add(choice("Metadatos", mi[minItems], () -> new Dlg(this).setTitle("Metadatos").setItems(mi, (d, w) -> { minItems = w; refresh(this::batchScreen); }).show()));
        add(choice("Perfil", pr[prof], () -> new Dlg(this).setTitle("Perfil").setItems(pr, (d, w) -> { prof = w; refresh(this::batchScreen); }).show()));
        add(button("Empezar", true, this::runBatch));
        add(sub("El perfil Extrema no está en la limpieza masiva porque recomprime y pierde calidad: úsalo foto por foto. Los filtros de cantidad de metadatos hacen que el proceso tarde más porque cada archivo se analiza antes."));
    }

    private void refresh(Runnable screen) { back.pop(); go(screen); }

    private View choice(String label, String value, Runnable r) {
        LinearLayout b = box();
        b.addView(Ui.text(this, label, 12, 0xFF999999, Gravity.START));
        b.addView(Ui.text(this, value, 15, Look.text(), Gravity.START));
        b.setOnClickListener(v -> r.run());
        return b;
    }

    private void runBatch() {
        final MetaClean.Profile p = prof == 0 ? MetaClean.BASIC : prof == 1 ? MetaClean.DEEP : MetaClean.custom(MetaLab.lastFlags(this));
        final int fScope = scope, fFmt = fmt, fAge = age, fMin = minItems;
        final File folder = scopeFolder;
        if (fScope == 2 && folder == null) { Util.toast(this, "Elige un álbum o carpeta"); return; }
        final int[] okN = {0}, errN = {0}, remN = {0}, skipN = {0};
        final String[] verify = {""};
        Work.run(this, "Limpieza masiva", pr -> {
            List<File> all = new ArrayList<>();
            if (fScope == 2) MetaLab.walk(folder, all, 6); else MetaLab.walk(Util.ROOT, all, 0);
            long now = System.currentTimeMillis();
            long maxAge = fAge == 1 ? 7L : fAge == 2 ? 30L : fAge == 3 ? 365L : 0;
            List<File> sel = new ArrayList<>();
            for (File f : all) {
                boolean video = Util.isVideo(f);
                if (fScope == 0 && video || fScope == 1 && !video) continue;
                String k = MetaScan.kind(f);
                if (fFmt == 1 && !k.equals("jpeg") || fFmt == 2 && !k.equals("png") || fFmt == 3 && !k.equals("webp") || fFmt == 4 && !k.equals("gif")) continue;
                if (maxAge > 0 && now - f.lastModified() > maxAge * 86400000L) continue;
                sel.add(f);
            }
            File dir = new File(MetaLab.outDir(), new java.text.SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(new Date()));
            int need = fMin == 1 ? 1 : fMin == 2 ? 3 : fMin == 3 ? 6 : 0;
            int n = 0;
            for (File f : sel) {
                if (pr.cancelled()) throw new Archives.Cancelled();
                pr.step(n++, sel.size(), f.getName());
                try {
                    if (need > 0 && MetaScan.scan(f).identifiable() < need) { skipN[0]++; continue; }
                    MetaClean.Outcome o = MetaClean.clean(f, dir, p);
                    okN[0]++;
                    remN[0] += o.removed.size();
                    MetaLab.log("Masiva " + p.name, f, o.before.format, o.removed.size(), o.verifyMessage, "");
                } catch (IOException | RuntimeException e) {
                    errN[0]++;
                    MetaLab.log("Masiva " + p.name, f, "", 0, "", String.valueOf(e.getMessage()));
                }
            }
            Util.scan(this, dir);
        }, err -> {
            if (err instanceof Archives.Cancelled) Util.toast(this, "Cancelado: lo ya limpiado se conserva");
            else if (err != null) Work.say(this, "Error", Work.message(err));
            else Work.say(this, "Listo", okN[0] + " archivos limpiados y verificados\n" + remN[0] + " datos quitados\n" + skipN[0] + " omitidos por el filtro\n" + errN[0] + " con error\n\nLas copias están en Pictures/Copias limpias.");
        });
    }

    // ---------- traces ----------
    private void tracesScreen() {
        add(topBar("Detector de rastros"));
        add(title("Detector de rastros"));
        add(sub("Busca lo que sobrevive en una carpeta, por ejemplo tus copias limpias: GPS residual, miniaturas, datos repetidos, edición, comentarios, perfiles de color y datos tras el final de la imagen."));
        add(button("Revisar Copias limpias", true, () -> traces(MetaLab.outDir())));
        add(button("Elegir otra carpeta", false, () -> MovePicker.pick(this, "Carpeta a revisar", this::traces)));
    }

    private void traces(File dir) {
        final StringBuilder sb = new StringBuilder();
        final int[] cnt = new int[3];
        Work.run(this, "Buscando rastros…", pr -> {
            List<File> l = new ArrayList<>();
            MetaLab.walkAll(dir, l, 0);
            int n = 0;
            for (File f : l) {
                if (pr.cancelled()) throw new Archives.Cancelled();
                pr.step(n++, l.size(), f.getName());
                try {
                    MetaScan.Result r = MetaScan.scan(f);
                    cnt[0]++;
                    List<String> t = new ArrayList<>();
                    if (r.hasGps()) t.add("GPS residual");
                    Set<String> keys = new HashSet<>();
                    for (MetaScan.Item i : r.items) {
                        if (i.cat.equals(MetaScan.C_THUMB)) t.add("miniatura incrustada");
                        if (i.cat.equals(MetaScan.C_XMP) || i.cat.equals(MetaScan.C_IPTC)) t.add("bloque " + i.cat);
                        if (i.cat.equals(MetaScan.C_SOFT)) t.add("firma de programa: " + i.value);
                        if (i.cat.equals(MetaScan.C_COM)) t.add("comentario oculto");
                        if (i.cat.equals(MetaScan.C_HID)) t.add("estructura oculta: " + i.key);
                        if (i.cat.equals(MetaScan.C_DEV) || i.cat.equals(MetaScan.C_AUTH) || i.cat.equals(MetaScan.C_DATE)) t.add(i.key);
                        if (!keys.add(i.key.replaceAll("^(XMP|IPTC|EXIF)\\s*[·:-]?\\s*", "") + "|" + i.value)) t.add("dato repetido: " + i.key);
                    }
                    if (!t.isEmpty()) {
                        cnt[1]++;
                        sb.append("• ").append(f.getName()).append("\n   ").append(String.join(", ", new LinkedHashSet<>(t))).append("\n");
                    }
                } catch (IOException | RuntimeException e) { cnt[2]++; }
            }
        }, err -> {
            if (err instanceof Archives.Cancelled) return;
            if (err != null) { Work.say(this, "Error", Work.message(err)); return; }
            String head = cnt[0] + " archivos revisados, " + cnt[1] + " con rastros" + (cnt[2] > 0 ? ", " + cnt[2] + " no legibles" : "") + ".\n\n";
            MetaLab.log("Rastros", dir, "", cnt[1], cnt[1] == 0 ? "Sin rastros" : "Con rastros", "");
            Work.say(this, "Detector de rastros", head + (sb.length() == 0 ? "No se encontraron rastros que el laboratorio pueda leer." : sb.toString()));
        });
    }

    // ---------- rules ----------
    private void rulesScreen() {
        add(topBar("Automatización"));
        add(title("Reglas"));
        add(sub("Nunca se modifican originales sin tu permiso: las reglas solo actúan sobre copias que se envían."));
        rule("Quitar siempre los metadatos al compartir", Shares.always(this), v -> Shares.setAlways(this, v));
        rule("Al compartir, quitar solo ubicación y números de serie (JPEG, PNG, WebP)", MetaLab.rule(this, "gpsonly", false), v -> MetaLab.setRule(this, "gpsonly", v));
        rule("Preguntar antes de compartir una foto con ubicación, aunque siempre se limpie", MetaLab.rule(this, "askgps", true), v -> MetaLab.setRule(this, "askgps", v));
        rule("Recordar el último perfil de limpieza", MetaLab.rule(this, "remember", true), v -> MetaLab.setRule(this, "remember", v));
        add(sub("Todavía no hay reglas para analizar archivos importados ni limpiar lo exportado desde la bóveda."));
    }

    private void rule(String text, boolean on, java.util.function.Consumer<Boolean> set) {
        Switch s = new Switch(this);
        s.setText(text);
        s.setTextColor(Look.text());
        s.setChecked(on);
        s.setOnCheckedChangeListener((b, v) -> set.accept(v));
        LinearLayout bx = box();
        bx.addView(s);
        add(bx);
    }

    // ---------- history ----------
    private void historyScreen() {
        add(topBar("Historial"));
        add(title("Historial"));
        List<MetaLab.Entry> h = MetaLab.history();
        if (h.isEmpty()) add(sub("Aún no hay operaciones."));
        else add(button("Borrar historial", false, () -> Util.confirm(this, "¿Borrar todo el historial? Los archivos no se tocan.", () -> { MetaLab.clearHistory(); refresh(this::historyScreen); })));
        for (int i = 0; i < Math.min(h.size(), 150); i++) {
            MetaLab.Entry e = h.get(i);
            LinearLayout b = box();
            b.addView(Ui.text(this, e.op + " · " + e.name, 14, Look.text(), Gravity.START));
            String d = MetaLab.when(e.time) + (e.format.isEmpty() ? "" : " · " + e.format) + (e.removed > 0 ? " · " + e.removed + " quitados" : "");
            b.addView(Ui.text(this, d, 12, 0xFF999999, Gravity.START));
            if (!e.verify.isEmpty()) b.addView(Ui.text(this, "Verificación: " + e.verify, 12, 0xFF4CBB50, Gravity.START));
            if (!e.error.isEmpty()) b.addView(Ui.text(this, "Error: " + e.error, 12, 0xFFEF5A6F, Gravity.START));
            add(b);
        }
    }
}
