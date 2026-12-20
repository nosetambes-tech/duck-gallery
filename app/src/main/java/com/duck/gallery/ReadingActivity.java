package com.duck.gallery;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.*;
import android.widget.*;

import java.io.*;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** LECTURA: the library of books and documents. */
public class ReadingActivity extends Activity {
    private static final int IMPORT = 91;
    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout page, chipsRow, banner;
    private GridView grid;
    private EditText search;
    private TextView empty;
    private View searchBar;
    private String filter = "all", query = "";
    private final List<ReadLib.Rec> shown = new ArrayList<>();
    private BaseAdapter adapter;
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> covers = new LruCache<String, Bitmap>(12 << 20) { @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); } };

    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        filter = ReadPrefs.p(this).getString("libFilter", "all");
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        page.setBackgroundColor(Look.background());

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(4), dp(4), dp(4), 0);
        head.addView(Ui.icon(this, R.drawable.ic_menu, this::drawer), dp(48), dp(48));
        TextView t = Ui.text(this, "Lectura", 24, Look.text(), Gravity.START | Gravity.CENTER_VERTICAL);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        head.addView(Ui.icon(this, R.drawable.ic_search, () -> { searchBar.setVisibility(searchBar.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE); if (searchBar.getVisibility() == View.VISIBLE) { search.requestFocus(); } else { search.setText(""); } }), dp(48), dp(48));
        head.addView(Ui.icon(this, R.drawable.ic_usage, () -> startActivity(new Intent(this, ReadStatsActivity.class))), dp(48), dp(48));
        head.addView(Ui.icon(this, R.drawable.ic_more, this::menu), dp(48), dp(48));
        page.addView(head);

        search = new EditText(this);
        search.setHint("Buscar por título o autor");
        search.setSingleLine();
        search.setTextColor(Look.text());
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b2, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b2, int c) { query = s.toString().trim().toLowerCase(Locale.ROOT); refresh(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        LinearLayout sb = new LinearLayout(this);
        sb.setPadding(dp(16), 0, dp(16), 0);
        sb.addView(search, -1, -2);
        searchBar = sb;
        sb.setVisibility(View.GONE);
        page.addView(sb);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        chipsRow = new LinearLayout(this);
        chipsRow.setPadding(dp(12), dp(6), dp(12), dp(6));
        hs.addView(chipsRow);
        page.addView(hs);

        banner = new LinearLayout(this);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackground(Ui.round(this, Look.card(), 18));
        banner.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.setMargins(dp(14), dp(2), dp(14), dp(8));
        page.addView(banner, bl);

        grid = new GridView(this);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(dp(104));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setVerticalSpacing(dp(10));
        grid.setHorizontalSpacing(dp(8));
        grid.setPadding(dp(12), dp(4), dp(12), dp(12));
        grid.setClipToPadding(false);
        grid.setSelector(new android.graphics.drawable.ColorDrawable(0));
        adapter = new Cells();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, i, id) -> ReadLib.open(this, shown.get(i)));
        grid.setOnItemLongClickListener((p, v, i, id) -> { bookMenu(shown.get(i)); return true; });
        FrameLayout body = new FrameLayout(this);
        body.addView(grid, -1, -1);
        empty = Ui.text(this, "", 15, 0xFF999999, Gravity.CENTER);
        empty.setPadding(dp(32), 0, dp(32), 0);
        body.addView(empty, -1, -1);
        page.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(page);
    }

    @Override protected void onResume() { super.onResume(); refresh(); }

    @Override protected void onDestroy() { super.onDestroy(); pool.shutdownNow(); covers.evictAll(); }

    @Override public void onBackPressed() {
        if (drawer.isOpen()) { drawer.close(); return; }
        if (searchBar.getVisibility() == View.VISIBLE) { search.setText(""); searchBar.setVisibility(View.GONE); } else super.onBackPressed();
    }

    // ---------- list ----------
    private void refresh() {
        buildChips();
        shown.clear();
        List<ReadLib.Rec> all = new ArrayList<>(ReadLib.all());
        for (ReadLib.Rec r : all) {
            if (!query.isEmpty() && !(r.title.toLowerCase(Locale.ROOT).contains(query) || r.author.toLowerCase(Locale.ROOT).contains(query))) continue;
            boolean ok;
            if (filter.equals("reading")) ok = r.progress > 0.001f && !r.finished;
            else if (filter.equals("fav")) ok = r.fav;
            else if (filter.equals("done")) ok = r.finished;
            else if (filter.equals("recent")) ok = r.opened > 0;
            else if (filter.startsWith("cat:")) ok = ReadLib.category(r.format).equals(filter.substring(4));
            else if (filter.startsWith("col:")) ok = r.cols.contains(filter.substring(4));
            else ok = true;
            if (ok) shown.add(r);
        }
        int sort = ReadPrefs.p(this).getInt("libSort", 0);
        if (filter.equals("recent") || sort == 0) Collections.sort(shown, (a, c) -> Long.compare(Math.max(c.opened, c.added), Math.max(a.opened, a.added)));
        else if (sort == 1) Collections.sort(shown, (a, c) -> a.title.compareToIgnoreCase(c.title));
        else if (sort == 2) Collections.sort(shown, (a, c) -> a.author.compareToIgnoreCase(c.author));
        else if (sort == 3) Collections.sort(shown, (a, c) -> Long.compare(c.added, a.added));
        else Collections.sort(shown, (a, c) -> Float.compare(c.progress, a.progress));
        if (filter.equals("recent") && shown.size() > 30) shown.subList(30, shown.size()).clear();
        adapter.notifyDataSetChanged();
        if (shown.isEmpty()) {
            empty.setVisibility(View.VISIBLE);
            empty.setText(all.isEmpty() ? "Tu biblioteca está vacía.\n\nToca ⋮ para importar libros o buscar los que ya tienes en el teléfono.\nFormatos: EPUB, PDF, TXT, HTML, RTF, DOCX, CBZ y CBR."
                    : "No hay libros en esta vista.");
        } else empty.setVisibility(View.GONE);
        // continue-reading banner
        banner.removeAllViews();
        ReadLib.Rec last = null;
        for (ReadLib.Rec r : all) if (r.opened > 0 && !r.finished && !r.missing && (last == null || r.opened > last.opened)) last = r;
        if (last == null || !query.isEmpty()) { ((View) banner).setVisibility(View.GONE); return; }
        ((View) banner).setVisibility(View.VISIBLE);
        final ReadLib.Rec lr = last;
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackground(Ui.round(this, Look.popup(), 8));
        iv.setClipToOutline(true);
        loadCover(lr, iv, null);
        banner.addView(iv, dp(40), dp(56));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(dp(12), 0, 0, 0);
        TextView a = Ui.text(this, "Continuar leyendo", 12, Ui.BLUE, Gravity.START);
        TextView b = Ui.text(this, lr.title, 15, Look.text(), Gravity.START);
        b.setSingleLine(); b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView c = Ui.text(this, Math.round(lr.progress * 100) + " % · " + lr.format, 12, 0xFF999999, Gravity.START);
        tx.addView(a); tx.addView(b); tx.addView(c);
        banner.addView(tx, new LinearLayout.LayoutParams(0, -2, 1));
        banner.addView(Ui.icon(this, R.drawable.ic_play, null), dp(44), dp(44));
        banner.setOnClickListener(v -> ReadLib.open(this, lr));
    }

    private void buildChips() {
        chipsRow.removeAllViews();
        chip("Todos", "all");
        chip("Recientes", "recent");
        chip("Leyendo", "reading");
        chip("Favoritos", "fav");
        chip("Terminados", "done");
        Set<String> present = new LinkedHashSet<>();
        for (ReadLib.Rec r : ReadLib.all()) present.add(ReadLib.category(r.format));
        for (String c : ReadLib.CATEGORIES) if (present.contains(c)) chip(c, "cat:" + c);
        for (String c : ReadLib.collections(this)) chip("📚 " + c, "col:" + c);
    }

    private void chip(String label, String key) {
        boolean on = filter.equals(key);
        TextView t = Ui.text(this, label, 13, on ? Color.WHITE : Look.text(), Gravity.CENTER);
        t.setBackground(Ui.round(this, on ? Ui.BLUE : Look.card(), 16));
        t.setPadding(dp(14), dp(7), dp(14), dp(7));
        t.setOnClickListener(v -> { filter = key; ReadPrefs.p(this).edit().putString("libFilter", key).apply(); refresh(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = dp(8);
        chipsRow.addView(t, lp);
    }

    private final class Cells extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View v, ViewGroup g) {
            LinearLayout cell;
            if (v instanceof LinearLayout) cell = (LinearLayout) v; else {
                cell = new LinearLayout(ReadingActivity.this);
                cell.setOrientation(LinearLayout.VERTICAL);
                FrameLayout fr = new FrameLayout(ReadingActivity.this);
                ImageView iv = new ImageView(ReadingActivity.this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setClipToOutline(true);
                fr.addView(iv, -1, -1);
                TextView ph = Ui.text(ReadingActivity.this, "", 12, Color.WHITE, Gravity.CENTER);
                ph.setPadding(dp(6), dp(6), dp(6), dp(6));
                fr.addView(ph, -1, -1);
                TextView fmt = Ui.text(ReadingActivity.this, "", 9, Color.WHITE, Gravity.CENTER);
                fmt.setBackground(Ui.round(ReadingActivity.this, 0xAA000000, 6));
                fmt.setPadding(dp(5), dp(1), dp(5), dp(1));
                FrameLayout.LayoutParams fl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
                fl.setMargins(dp(4), dp(4), 0, 0);
                fr.addView(fmt, fl);
                ImageView heart = new ImageView(ReadingActivity.this);
                heart.setImageResource(R.drawable.ic_heart);
                heart.setColorFilter(0xFFEF5A6F);
                fr.addView(heart, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP | Gravity.END));
                ProgressBar pb = new ProgressBar(ReadingActivity.this, null, android.R.attr.progressBarStyleHorizontal);
                pb.setMax(100);
                FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(-1, dp(4), Gravity.BOTTOM);
                fr.addView(pb, pl);
                cell.addView(fr, new LinearLayout.LayoutParams(-1, dp(150)));
                TextView title = Ui.text(ReadingActivity.this, "", 12, Look.text(), Gravity.START);
                title.setMaxLines(2); title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                title.setPadding(dp(2), dp(4), dp(2), 0);
                cell.addView(title);
                TextView au = Ui.text(ReadingActivity.this, "", 11, 0xFF999999, Gravity.START);
                au.setSingleLine(); au.setEllipsize(android.text.TextUtils.TruncateAt.END);
                au.setPadding(dp(2), 0, dp(2), 0);
                cell.addView(au);
            }
            ReadLib.Rec r = shown.get(i);
            FrameLayout fr = (FrameLayout) cell.getChildAt(0);
            ImageView iv = (ImageView) fr.getChildAt(0);
            TextView ph = (TextView) fr.getChildAt(1), fmt = (TextView) fr.getChildAt(2);
            ImageView heart = (ImageView) fr.getChildAt(3);
            ProgressBar pb = (ProgressBar) fr.getChildAt(4);
            iv.setBackground(Ui.round(ReadingActivity.this, coverColor(r), 10));
            iv.setTag(r.id);
            iv.setImageDrawable(null);
            ph.setText(r.title);
            ph.setVisibility(View.VISIBLE);
            loadCover(r, iv, ph);
            fmt.setText(r.format);
            heart.setVisibility(r.fav ? View.VISIBLE : View.GONE);
            pb.setVisibility(r.progress > 0.001f ? View.VISIBLE : View.GONE);
            pb.setProgress(Math.round(r.progress * 100));
            ((TextView) cell.getChildAt(1)).setText(r.title);
            ((TextView) cell.getChildAt(2)).setText(r.finished ? "✔ Terminado" : r.author);
            cell.setAlpha(r.missing ? 0.45f : 1f);
            return cell;
        }
    }

    private static int coverColor(ReadLib.Rec r) {
        int[] c = {0xFF5C6BC0, 0xFF26A69A, 0xFFEF6C00, 0xFF8E24AA, 0xFF00897B, 0xFFC2185B, 0xFF3949AB, 0xFF6D4C41};
        return c[Math.abs(r.id.hashCode()) % c.length];
    }

    private void loadCover(ReadLib.Rec r, ImageView iv, TextView placeholder) {
        Bitmap hit = covers.get(r.id);
        if (hit != null) { iv.setImageBitmap(hit); if (placeholder != null) placeholder.setVisibility(View.GONE); return; }
        File f = ReadLib.cover(r);
        if (!f.exists()) return;
        iv.setTag(r.id);
        pool.execute(() -> {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 1;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
            if (b == null) return;
            covers.put(r.id, b);
            h.post(() -> { if (r.id.equals(iv.getTag())) { iv.setImageBitmap(b); if (placeholder != null) placeholder.setVisibility(View.GONE); } });
        });
    }

    // ---------- menus ----------
    private final SideDrawer drawer = new SideDrawer(this);

    private void setFilter(String key) {
        filter = key;
        ReadPrefs.p(this).edit().putString("libFilter", key).apply();
        refresh();
    }

    private void drawer() {
        drawer.open("Lectura", d -> {
            d.entry(R.drawable.ic_book, "Todos los libros", filter.equals("all"), () -> setFilter("all"));
            d.entry(R.drawable.ic_recent, "Recientes", filter.equals("recent"), () -> setFilter("recent"));
            d.entry(R.drawable.ic_bookmark, "Leyendo", filter.equals("reading"), () -> setFilter("reading"));
            d.entry(R.drawable.ic_heart, "Favoritos", filter.equals("fav"), () -> setFilter("fav"));
            d.entry(R.drawable.ic_check, "Terminados", filter.equals("done"), () -> setFilter("done"));
            Set<String> present = new LinkedHashSet<>();
            for (ReadLib.Rec r : ReadLib.all()) present.add(ReadLib.category(r.format));
            boolean any = false;
            for (String c : ReadLib.CATEGORIES) if (present.contains(c)) {
                if (!any) { d.section("Categorías"); any = true; }
                d.entry(R.drawable.ic_doc, c, filter.equals("cat:" + c), () -> setFilter("cat:" + c));
            }
            List<String> cols = new ArrayList<>(ReadLib.collections(this));
            if (!cols.isEmpty()) d.section("Colecciones");
            for (String c : cols) d.entry(R.drawable.ic_list, c, filter.equals("col:" + c), () -> setFilter("col:" + c));
            d.section("Biblioteca");
            d.entry(R.drawable.ic_download, "Importar libros…", false, this::importBooks);
            d.entry(R.drawable.ic_search, "Buscar libros en el teléfono", false, this::scanDialog);
            d.entry(R.drawable.ic_add, "Nueva colección", false, () -> newCollection(null));
            d.entry(R.drawable.ic_folder, "Administrar colecciones", false, this::manageCollections);
            d.entry(R.drawable.ic_sort, "Ordenar por…", false, this::sortDialog);
            d.entry(R.drawable.ic_usage, "Estadísticas", false, () -> startActivity(new Intent(this, ReadStatsActivity.class)));
        });
    }

    private void menu() {
        new Ui.Menu(this).title("Biblioteca")
                .add("Importar libros…", R.drawable.ic_download, this::importBooks)
                .add("Buscar libros en el teléfono", R.drawable.ic_search, this::scanDialog)
                .add("Nueva colección", R.drawable.ic_add, () -> newCollection(null))
                .add("Administrar colecciones", R.drawable.ic_folder, this::manageCollections)
                .add("Ordenar por…", R.drawable.ic_sort, this::sortDialog)
                .add("Estadísticas", R.drawable.ic_usage, () -> startActivity(new Intent(this, ReadStatsActivity.class)))
                .show();
    }

    private void sortDialog() {
        String[] n = {"Recientes", "Título", "Autor", "Fecha de agregado", "Progreso"};
        new Dlg(this).setTitle("Ordenar por").setSingleChoiceItems(n, ReadPrefs.p(this).getInt("libSort", 0), (d, i) -> { ReadPrefs.p(this).edit().putInt("libSort", i).apply(); d.dismiss(); refresh(); }).show();
    }

    private void bookMenu(ReadLib.Rec r) {
        new Ui.Menu(this).title(r.title)
                .add("Abrir", R.drawable.ic_book, () -> ReadLib.open(this, r))
                .add(r.fav ? "Quitar de favoritos" : "Añadir a favoritos", R.drawable.ic_heart, () -> { r.fav = !r.fav; ReadLib.save(); refresh(); })
                .add("Colecciones…", R.drawable.ic_folder, () -> collectionsFor(r))
                .add(r.finished ? "Marcar como no leído" : "Marcar como terminado", R.drawable.ic_check, () -> { r.finished = !r.finished; if (!r.finished && r.progress > 0.97f) { r.progress = 0; r.chapter = 0; r.within = 0; r.page = 0; } ReadLib.save(); refresh(); })
                .add("Editar título y autor", R.drawable.ic_edit, () -> editMeta(r))
                .add("Información", R.drawable.ic_info, () -> new Dlg(this).setTitle(r.title).setMessage("Autor: " + (r.author.isEmpty() ? "—" : r.author) + "\nFormato: " + r.format + "\nTamaño: " + ReadLib.sizeText(r.size) + "\nProgreso: " + Math.round(r.progress * 100) + " %\nTiempo leído: " + ReaderActivity.fmtTime(r.readSeconds) + "\nArchivo: " + r.path + (new File(r.path).exists() ? "" : "\n\n⚠ El archivo ya no está en el teléfono.")).setPositiveButton("Cerrar", null).show())
                .line()
                .add("Quitar de la biblioteca", R.drawable.ic_trash, () -> new Dlg(this).setTitle("¿Quitar de la biblioteca?").setMessage("Se olvida el progreso, los marcadores y las notas. El archivo no se borra.")
                        .setPositiveButton("Quitar", (d, w) -> { ReadLib.remove(r); refresh(); }).setNegativeButton("Cancelar", null).show())
                .show();
    }

    private void editMeta(ReadLib.Rec r) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(20), 0, dp(20), 0);
        EditText t = new EditText(this), a = new EditText(this);
        t.setText(r.title); a.setText(r.author);
        t.setHint("Título"); a.setHint("Autor");
        t.setTextColor(Look.text()); a.setTextColor(Look.text());
        l.addView(t); l.addView(a);
        new Dlg(this).setTitle("Editar").setView(l).setPositiveButton("Guardar", (d, w) -> {
            String nt = t.getText().toString().trim();
            if (!nt.isEmpty()) r.title = nt;
            r.author = a.getText().toString().trim();
            ReadLib.save(); refresh();
        }).setNegativeButton("Cancelar", null).show();
    }

    private void collectionsFor(ReadLib.Rec r) {
        List<String> cols = ReadLib.collections(this);
        if (cols.isEmpty()) { newCollection(r); return; }
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(20), 0, dp(20), 0);
        List<CheckBox> boxes = new ArrayList<>();
        for (String c : cols) { CheckBox cb = new CheckBox(this); cb.setText(c); cb.setTextColor(Look.text()); cb.setChecked(r.cols.contains(c)); boxes.add(cb); l.addView(cb); }
        new Dlg(this).setTitle("Colecciones").setView(l).setPositiveButton("Guardar", (d, w) -> {
            r.cols.clear();
            for (int i = 0; i < cols.size(); i++) if (boxes.get(i).isChecked()) r.cols.add(cols.get(i));
            ReadLib.save(); refresh();
        }).setNeutralButton("Nueva…", (d, w) -> newCollection(r)).setNegativeButton("Cancelar", null).show();
    }

    private void newCollection(ReadLib.Rec add) {
        EditText in = new EditText(this);
        in.setHint("Nombre de la colección");
        in.setSingleLine();
        in.setTextColor(Look.text());
        new Dlg(this).setTitle("Nueva colección").setView(in).setPositiveButton("Crear", (d, w) -> {
            String n = in.getText().toString().trim().replace("\n", " ");
            if (n.isEmpty()) return;
            List<String> cols = ReadLib.collections(this);
            if (!cols.contains(n)) { cols.add(n); ReadLib.setCollections(this, cols); }
            if (add != null) { add.cols.add(n); ReadLib.save(); }
            filter = "col:" + n;
            refresh();
        }).setNegativeButton("Cancelar", null).show();
    }

    private void manageCollections() {
        List<String> cols = ReadLib.collections(this);
        if (cols.isEmpty()) { Util.toast(this, "Aún no hay colecciones"); return; }
        new Dlg(this).setTitle("Colecciones").setItems(cols.toArray(new String[0]), (d, i) -> {
            String c = cols.get(i);
            new Ui.Menu(this).title(c)
                    .add("Renombrar", R.drawable.ic_edit, () -> {
                        EditText in = new EditText(this);
                        in.setText(c); in.setSingleLine(); in.setTextColor(Look.text());
                        new Dlg(this).setTitle("Renombrar").setView(in).setPositiveButton("Guardar", (d2, w) -> {
                            String n = in.getText().toString().trim();
                            if (n.isEmpty() || cols.contains(n)) return;
                            cols.set(i, n); ReadLib.setCollections(this, cols);
                            for (ReadLib.Rec r : ReadLib.all()) if (r.cols.remove(c)) r.cols.add(n);
                            ReadLib.save(); if (filter.equals("col:" + c)) filter = "col:" + n; refresh();
                        }).setNegativeButton("Cancelar", null).show();
                    })
                    .add("Eliminar (los libros se quedan)", R.drawable.ic_trash, () -> {
                        cols.remove(i); ReadLib.setCollections(this, cols);
                        for (ReadLib.Rec r : ReadLib.all()) r.cols.remove(c);
                        ReadLib.save(); if (filter.equals("col:" + c)) filter = "all"; refresh();
                    }).show();
        }).show();
    }

    // ---------- import and scan ----------
    private void importBooks() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/epub+zip", "application/pdf", "text/plain", "text/html", "application/rtf", "text/rtf",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/x-cbz", "application/vnd.comicbook+zip", "application/x-cbr",
                "application/vnd.comicbook-rar", "application/zip", "application/x-rar-compressed", "application/octet-stream"});
        startActivityForResult(i, IMPORT);
    }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        if (req != IMPORT || res != RESULT_OK || d == null) return;
        final List<Uri> uris = new ArrayList<>();
        if (d.getClipData() != null) for (int i = 0; i < d.getClipData().getItemCount(); i++) uris.add(d.getClipData().getItemAt(i).getUri());
        else if (d.getData() != null) uris.add(d.getData());
        if (uris.isEmpty()) return;
        final int[] ok = {0}, bad = {0};
        Work.run(this, "Importando libros…", p -> {
            int n = 0;
            for (Uri u : uris) {
                if (p.cancelled()) throw new Archives.Cancelled();
                String name = "libro";
                try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) { if (c != null && c.moveToFirst()) name = c.getString(0); } catch (RuntimeException ignored) { }
                name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
                p.step(n++, uris.size(), name);
                File probe = new File(name);
                if (!BookEngine.supported(probe)) { bad[0]++; continue; }
                File dst = Util.unique(ReadLib.libraryFolder(), name);
                try (InputStream in = getContentResolver().openInputStream(u); OutputStream os = new FileOutputStream(dst)) {
                    byte[] buf = new byte[1 << 16];
                    for (int k; (k = in.read(buf)) > 0; ) os.write(buf, 0, k);
                } catch (IOException | RuntimeException e) { dst.delete(); bad[0]++; continue; }
                if (ReadLib.add(this, dst) != null) ok[0]++; else { dst.delete(); bad[0]++; }
            }
        }, err -> {
            refresh();
            if (err instanceof Archives.Cancelled) return;
            if (err != null) { Work.say(this, "Error", Work.message(err)); return; }
            Util.toast(this, ok[0] + " importados" + (bad[0] > 0 ? ", " + bad[0] + " no compatibles o dañados" : ""));
        });
    }

    private void scanDialog() {
        String[] names = {"EPUB", "PDF", "Cómics CBZ y CBR", "Word (DOCX)", "RTF", "Texto (TXT)", "Páginas web (HTML)"};
        boolean[] on = {true, true, true, true, true, false, false};
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(20), 0, dp(20), 0);
        CheckBox[] cb = new CheckBox[names.length];
        for (int i = 0; i < names.length; i++) { cb[i] = new CheckBox(this); cb[i].setText(names[i]); cb[i].setTextColor(Look.text()); cb[i].setChecked(on[i]); l.addView(cb[i]); }
        l.addView(Ui.text(this, "TXT y HTML están apagados porque en el teléfono hay muchos que no son libros.", 12, 0xFF999999, Gravity.START));
        new Dlg(this).setTitle("Buscar en el teléfono").setView(l).setPositiveButton("Buscar", (d, w) -> {
            Set<String> kinds = new HashSet<>();
            if (cb[0].isChecked()) kinds.add("epub");
            if (cb[1].isChecked()) kinds.add("pdf");
            if (cb[2].isChecked()) { kinds.add("cbz"); kinds.add("cbr"); }
            if (cb[3].isChecked()) kinds.add("docx");
            if (cb[4].isChecked()) kinds.add("rtf");
            if (cb[5].isChecked()) kinds.add("txt");
            if (cb[6].isChecked()) kinds.add("html");
            if (kinds.isEmpty()) return;
            scan(kinds);
        }).setNegativeButton("Cancelar", null).show();
    }

    private void scan(Set<String> kinds) {
        final List<File> found = new ArrayList<>();
        Work.run(this, "Buscando libros…", p -> found.addAll(ReadLib.find(kinds, p)), err -> {
            if (err instanceof Archives.Cancelled) return;
            if (err != null) { Work.say(this, "Error", Work.message(err)); return; }
            if (found.isEmpty()) { Util.toast(this, "No se encontraron libros nuevos"); return; }
            new Dlg(this).setTitle("Se encontraron " + found.size() + " archivos").setMessage("¿Agregarlos a la biblioteca? Los archivos se quedan donde están.")
                    .setPositiveButton("Agregar", (d, w) -> addAll(found)).setNegativeButton("Cancelar", null).show();
        });
    }

    private void addAll(List<File> files) {
        final int[] ok = {0};
        Work.run(this, "Agregando…", p -> {
            int n = 0;
            for (File f : files) {
                if (p.cancelled()) throw new Archives.Cancelled();
                p.step(n++, files.size(), f.getName());
                if (ReadLib.add(this, f) != null) ok[0]++;
            }
        }, err -> { refresh(); if (err == null) Util.toast(this, ok[0] + " libros agregados" + (ok[0] < files.size() ? " (" + (files.size() - ok[0]) + " no se pudieron leer)" : "")); });
    }
}
