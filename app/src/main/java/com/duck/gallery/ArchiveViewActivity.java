package com.duck.gallery;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;

import java.io.File;
import java.util.*;

/**
 * Opens a compressed file without extracting it: browse its folders, search, select entries,
 * open one, or extract / copy what you pick. Independent from the rest of the Archivador.
 */
public class ArchiveViewActivity extends Activity {
    private static final int GREY = 0xFF999999;

    private File arc;
    private List<Archives.Item> all = new ArrayList<>();
    private final Map<String, List<Archives.Item>> kids = new HashMap<>();
    private String prefix = "", query = "", error;
    private boolean loading = true, selecting;
    private final Set<String> picked = new LinkedHashSet<>();
    private final List<Archives.Item> shown = new ArrayList<>();

    private ListView list;
    private BaseAdapter adapter;
    private TextView empty;
    private LinearLayout bar;
    private View header;

    @Override protected void onCreate(Bundle state) {
        Look.apply(this);
        super.onCreate(state);
        String path = getIntent().getStringExtra("path");
        arc = path == null ? null : new File(path);
        if (arc == null || !arc.isFile()) { finish(); return; }
        if (state != null) prefix = state.getString("prefix", "");
        Archives.cleanCache(this);

        FrameLayout stage = new FrameLayout(this);
        stage.setFitsSystemWindows(true);
        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(96));
        adapter = new BaseAdapter() {
            public int getCount() { return shown.size() + 1; }
            public Object getItem(int i) { return i; }
            public long getItemId(int i) { return i; }
            @Override public int getViewTypeCount() { return 2; }
            @Override public int getItemViewType(int i) { return i == 0 ? IGNORE_ITEM_VIEW_TYPE : 1; }
            public View getView(int i, View old, ViewGroup parent) {
                if (i == 0) {
                    if (header == null) header = headerView();
                    return header;
                }
                return row(old, shown.get(i - 1));
            }
        };
        list.setAdapter(adapter);
        stage.addView(list, -1, -1);
        empty = Ui.text(this, "", 15, GREY, Gravity.CENTER);
        empty.setPadding(dp(40), dp(220), dp(40), 0);
        stage.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.setBackground(Ui.round(this, Look.bar(), 36));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, dp(68), Gravity.BOTTOM);
        lp.setMargins(dp(12), 0, dp(12), dp(10));
        stage.addView(bar, lp);
        setContentView(stage);
        refresh();
        load(false);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("prefix", prefix);
    }

    private int dp(float v) { return Ui.dp(this, v); }

    // ---- Loading ----

    private void load(boolean afterPassword) {
        loading = true;
        error = null;
        refresh();
        final List<Archives.Item>[] result = new List[1];
        Work.run(this, "Abriendo…", p -> {
            File real = Archives.resolve(this, arc, p);
            result[0] = Archives.list(real, ArchiveDialogs.password(arc));
        }, err -> {
            loading = false;
            if (err == null) {
                all = result[0];
                kids.clear();
                for (Archives.Item i : all) {
                    List<Archives.Item> l = kids.get(i.parent());
                    if (l == null) kids.put(i.parent(), l = new ArrayList<>());
                    l.add(i);
                }
                refresh();
            } else if (err instanceof Archives.Password) {
                Work.password(this, arc.getName(), ((Archives.Password) err).wrong, s -> {
                    ArchiveDialogs.remember(arc, s);
                    load(true);
                });
                error = "Archivo protegido con contraseña";
                refresh();
            } else {
                error = Work.message(err);
                if (err instanceof Archives.Cancelled) { finish(); return; }
                refresh();
                Work.say(this, "No se pudo abrir", error);
            }
        });
    }

    // ---- State -> screen ----

    private void refresh() {
        shown.clear();
        String q = query.toLowerCase(Locale.ROOT);
        if (!loading && error == null) {
            if (!q.isEmpty()) {
                for (Archives.Item i : all) if (i.name().toLowerCase(Locale.ROOT).contains(q)) shown.add(i);
            } else {
                List<Archives.Item> l = kids.get(prefix);
                if (l != null) shown.addAll(l);
            }
            shown.sort((a, b) -> a.dir != b.dir ? (a.dir ? -1 : 1) : a.name().compareToIgnoreCase(b.name()));
        }
        picked.retainAll(paths());
        header = null;
        empty.setText(loading ? "" : error != null ? error : shown.isEmpty()
                ? (q.isEmpty() ? "Esta carpeta está vacía" : "Nada coincide con la búsqueda") : "");
        buttons();
        adapter.notifyDataSetChanged();
    }

    private Set<String> paths() {
        Set<String> s = new HashSet<>();
        for (Archives.Item i : all) s.add(i.path);
        return s;
    }

    private String type(Archives.Item i) {
        if (i.dir) return "Carpeta";
        String k = Archives.kind(i.name());
        if (k != null) return "Comprimido " + Archives.label(k);
        int dot = i.name().lastIndexOf('.');
        return dot > 0 && dot < i.name().length() - 1 ? i.name().substring(dot + 1).toUpperCase(Locale.ROOT) : "Archivo";
    }

    // ---- Header and rows ----

    private View headerView() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        String text = selecting ? picked.size() + (picked.size() == 1 ? " seleccionado" : " seleccionados") : arc.getName();
        TextView t = Ui.text(this, text, text.length() > 18 ? 24 : 32, Look.text(), Gravity.CENTER);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        t.setPadding(dp(24), 0, dp(24), 0);
        box.addView(t, new LinearLayout.LayoutParams(-1, dp(130)));
        String where = prefix.isEmpty() ? "Raíz" : "Raíz  ›  " + prefix.replace("/", "  ›  ");
        TextView path = Ui.text(this, where, 13, GREY, Gravity.CENTER);
        path.setPadding(dp(24), 0, dp(24), dp(4));
        box.addView(path);
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(dp(8), 0, dp(8), 0);
        actions.addView(Ui.icon(this, R.drawable.ic_back, this::back), dp(52), dp(52));
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        if (selecting) {
            TextView all2 = Ui.text(this, "Todo", 16, Ui.BLUE, Gravity.CENTER);
            all2.setTypeface(Typeface.DEFAULT_BOLD);
            all2.setPadding(dp(14), dp(10), dp(14), dp(10));
            all2.setOnClickListener(v -> selectAll());
            actions.addView(all2);
            TextView cancel = Ui.text(this, "Cancelar", 16, Look.text(), Gravity.CENTER);
            cancel.setPadding(dp(14), dp(10), dp(14), dp(10));
            cancel.setOnClickListener(v -> { selecting = false; picked.clear(); refresh(); });
            actions.addView(cancel);
        } else if (!loading && error == null) {
            actions.addView(Ui.icon(this, R.drawable.ic_search, () ->
                    Util.ask(this, "Buscar en el archivo", query, s -> { query = s; refresh(); })), dp(52), dp(52));
            actions.addView(Ui.icon(this, R.drawable.ic_more, this::more), dp(52), dp(52));
        }
        box.addView(actions, new LinearLayout.LayoutParams(-1, dp(56)));
        if (!query.isEmpty() && !selecting) {
            TextView clear = Ui.text(this, "✕  Quitar búsqueda: " + query, 14, Ui.BLUE, Gravity.CENTER);
            clear.setPadding(0, dp(10), 0, dp(10));
            clear.setOnClickListener(v -> { query = ""; refresh(); });
            box.addView(clear);
        }
        return box;
    }

    private static final class Holder {
        LinearLayout line;
        ImageView icon;
        TextView name, detail, check;
    }

    private View row(View old, Archives.Item it) {
        Holder h;
        FrameLayout outer;
        if (old != null && old.getTag() instanceof Holder) {
            outer = (FrameLayout) old;
            h = (Holder) old.getTag();
        } else {
            outer = new FrameLayout(this);
            outer.setPadding(dp(12), dp(4), dp(12), dp(4));
            h = new Holder();
            h.line = new LinearLayout(this);
            h.line.setGravity(Gravity.CENTER_VERTICAL);
            h.line.setPadding(dp(16), dp(10), dp(16), dp(10));
            h.icon = new ImageView(this);
            h.line.addView(h.icon, dp(44), dp(44));
            LinearLayout words = new LinearLayout(this);
            words.setOrientation(LinearLayout.VERTICAL);
            words.setPadding(dp(16), 0, dp(8), 0);
            h.name = Ui.text(this, "", 16, Look.text(), Gravity.START);
            h.name.setMaxLines(1);
            h.name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            words.addView(h.name);
            h.detail = Ui.text(this, "", 13, GREY, Gravity.START);
            h.detail.setMaxLines(1);
            h.detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(h.detail);
            h.line.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            h.check = Ui.text(this, "", 20, GREY, Gravity.CENTER);
            h.line.addView(h.check);
            outer.addView(h.line, -1, -2);
            outer.setTag(h);
        }
        boolean on = picked.contains(it.path);
        h.line.setBackground(Ui.round(this, on ? (Ui.BLUE & 0xFFFFFF | 0x55000000) : Look.card(), 18));
        android.graphics.drawable.Drawable badge = it.dir ? null : Archives.badge(this, it.name());
        h.icon.setColorFilter(null);
        h.icon.setPadding(0, 0, 0, 0);
        if (badge != null) {
            h.icon.setBackground(null);
            h.icon.setImageDrawable(badge);
        } else {
            int c = it.dir ? -1 : ArchiveActivity.classify(it.name());
            h.icon.setImageResource(it.dir ? R.drawable.ic_folder : ArchiveActivity.CAT_ICONS[c]);
            h.icon.setColorFilter(Color.WHITE);
            h.icon.setPadding(dp(9), dp(9), dp(9), dp(9));
            h.icon.setBackground(Ui.round(this, it.dir ? 0xFFF0A93B : ArchiveActivity.CAT_COLORS[c], 12));
        }
        h.name.setText(it.name());
        StringBuilder d = new StringBuilder(type(it));
        if (!it.dir) d.append("  ·  ").append(Formatter.formatFileSize(this, it.size));
        if (it.time > 0) d.append("  ·  ").append(DateFormat.format("d MMM yyyy", it.time));
        if (!query.isEmpty() && !it.parent().isEmpty()) d.append("  ·  ").append(it.parent());
        h.detail.setText(d);
        h.check.setText(selecting ? (on ? "✓" : "○") : "");
        h.check.setTextColor(on ? Ui.BLUE : GREY);
        h.line.setOnClickListener(v -> tap(it));
        h.line.setOnLongClickListener(v -> {
            if (!selecting) { selecting = true; picked.add(it.path); refresh(); }
            else tap(it);
            return true;
        });
        return outer;
    }

    // ---- Actions ----

    private void tap(Archives.Item it) {
        if (selecting) {
            if (!picked.remove(it.path)) picked.add(it.path);
            refresh();
        } else if (it.dir) {
            prefix = it.path;
            query = "";
            refresh();
            list.setSelection(0);
        } else openEntry(it);
    }

    private void selectAll() {
        if (picked.size() == shown.size()) picked.clear();
        else for (Archives.Item i : shown) picked.add(i.path);
        refresh();
    }

    private void buttons() {
        bar.removeAllViews();
        bar.setVisibility(selecting ? View.VISIBLE : View.GONE);
        if (!selecting) return;
        action("Extraer", R.drawable.ic_extract, () -> ArchiveDialogs.extractMenu(this, arc, new ArrayList<>(picked), this::leave));
        action("Copiar a…", R.drawable.ic_copy, () -> Pick.folder(this, arc.getParentFile(), "Copiar aquí",
                f -> ArchiveDialogs.extract(this, arc, new ArrayList<>(picked), f, false, this::leave)));
        action("Todo", R.drawable.ic_selectall, this::selectAll);
    }

    private void leave() { selecting = false; picked.clear(); refresh(); }

    private void action(String name, int icon, Runnable run) {
        TextView t = Ui.text(this, name, 13, Look.text(), Gravity.CENTER);
        t.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        t.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(Look.text()));
        t.setPadding(0, dp(8), 0, dp(4));
        t.setAlpha(picked.isEmpty() && !name.equals("Todo") ? 0.4f : 1f);
        t.setOnClickListener(v -> { if (!picked.isEmpty() || name.equals("Todo")) run.run(); });
        bar.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private void more() {
        new Ui.Menu(this)
                .add("Extraer todo", R.drawable.ic_extract, () -> ArchiveDialogs.extractMenu(this, arc, null, null))
                .add("Seleccionar", R.drawable.ic_selectall, () -> { selecting = true; refresh(); })
                .add("Comprobar integridad", R.drawable.ic_check, () -> ArchiveDialogs.test(this, arc))
                .add("Propiedades", R.drawable.ic_info, this::info)
                .show();
    }

    private void info() {
        long bytes = 0;
        int files = 0, dirs = 0;
        for (Archives.Item i : all) { if (i.dir) dirs++; else { files++; bytes += i.size; } }
        String k = Archives.kind(arc);
        Work.say(this, "Propiedades", "Nombre: " + arc.getName() + "\nFormato: " + Archives.label(k)
                + "\nTamaño comprimido: " + Formatter.formatFileSize(this, arc.length())
                + "\nTamaño descomprimido: " + Formatter.formatFileSize(this, bytes)
                + "\nContenido: " + files + " archivos, " + dirs + " carpetas"
                + "\nUbicación: " + arc.getParent());
    }

    /** Opens one entry: it is extracted to a temporary folder and shown with the matching app. */
    private void openEntry(Archives.Item it) {
        File dir = getExternalFilesDir("preview");
        if (dir == null) { Util.toast(this, "No hay almacenamiento disponible para abrir el archivo"); return; }
        long old = System.currentTimeMillis() - 24L * 3600 * 1000;
        File[] stale = dir.listFiles();
        if (stale != null) for (File f : stale) if (f.lastModified() < old) Archives.deleteTree(f);
        File tmp = new File(dir, Long.toHexString(System.nanoTime()));
        tmp.mkdirs();
        final List<File>[] made = new List[1];
        Work.run(this, "Abriendo " + it.name(), p -> {
            File real = Archives.resolve(this, arc, p);
            made[0] = Archives.extract(real, ArchiveDialogs.password(arc), Collections.singletonList(it.path), tmp, false, p);
        }, err -> {
            if (err == null && made[0] != null && !made[0].isEmpty()) show(made[0].get(0));
            else if (err instanceof Archives.Password) {
                Work.password(this, arc.getName(), ((Archives.Password) err).wrong, s -> { ArchiveDialogs.remember(arc, s); openEntry(it); });
            } else if (!(err instanceof Archives.Cancelled)) Work.say(this, "No se pudo abrir", err == null ? "El archivo no tiene contenido" : Work.message(err));
            if (err != null) Archives.deleteTree(tmp);
        });
    }

    private void show(File f) {
        if (ReadLib.isBookName(f.getName())) {
            ReadLib.openFile(this, f);
        } else if (Archives.isArchive(f)) {
            startActivity(new Intent(this, ArchiveViewActivity.class).putExtra("path", f.getPath()));
        } else if (Util.isMedia(f)) {
            ViewerActivity.sequence = new ArrayList<>(Collections.singletonList(f));
            startActivity(new Intent(this, ViewerActivity.class).putExtra("path", f.getPath()));
        } else {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(ArchiveProvider.uri(f), ArchiveProvider.mime(f))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            } catch (ActivityNotFoundException | SecurityException e) {
                Util.toast(this, "No hay una app para abrir este archivo");
            }
        }
    }

    private void back() {
        if (selecting) { leave(); }
        else if (!query.isEmpty()) { query = ""; refresh(); }
        else if (!prefix.isEmpty()) {
            int s = prefix.lastIndexOf('/');
            prefix = s < 0 ? "" : prefix.substring(0, s);
            refresh();
            list.setSelection(0);
        } else finish();
    }

    @Override public void onBackPressed() { back(); }
}
