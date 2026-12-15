package com.duck.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

/** Archive for any kind of file: documents, audio, video, photos. Folders inside folders, import, move, send. */
public class ArchiveActivity extends Activity {
    static final File ROOT = new File(Util.ROOT, "Documents/DuckArchivo");
    private static final int PICK = 7;

    private File dir = ROOT;
    private String query = "";
    private boolean selecting;
    private final List<File> items = new ArrayList<>();
    private final Set<File> picked = new LinkedHashSet<>();
    private FrameLayout stage, busy;
    private ListView list;
    private BaseAdapter adapter;
    private LinearLayout bar;
    private TextView empty;
    private View header;

    @Override protected void onCreate(Bundle state) {
        Look.apply(this);
        super.onCreate(state);
        ROOT.mkdirs();
        try { new File(ROOT, ".nomedia").createNewFile(); } catch (IOException ignored) { } // keeps it out of the gallery
        if (state != null && state.getString("dir") != null) {
            File d = new File(state.getString("dir"));
            if (d.isDirectory() && d.getPath().startsWith(ROOT.getPath())) dir = d;
        }
        stage = new FrameLayout(this);
        stage.setFitsSystemWindows(true);
        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(96));
        adapter = new BaseAdapter() {
            public int getCount() { return items.size() + 1; }
            public Object getItem(int i) { return i; }
            public long getItemId(int i) { return i; }
            @Override public int getViewTypeCount() { return 1; }
            @Override public int getItemViewType(int i) { return IGNORE_ITEM_VIEW_TYPE; }
            public View getView(int i, View old, ViewGroup parent) {
                if (i == 0) {
                    if (header == null) header = headerView();
                    return header;
                }
                return row(items.get(i - 1));
            }
        };
        list.setAdapter(adapter);
        stage.addView(list, -1, -1);
        empty = Ui.text(this, "", 15, 0xFF999999, Gravity.CENTER);
        empty.setPadding(dp(40), dp(200), dp(40), 0);
        stage.addView(empty, new FrameLayout.LayoutParams(-1, -1));

        bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.setBackground(Ui.round(this, Look.bar(), 36));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, dp(68), Gravity.BOTTOM);
        lp.setMargins(dp(12), 0, dp(12), dp(10));
        stage.addView(bar, lp);

        busy = new FrameLayout(this);
        busy.setBackgroundColor(0x99000000);
        busy.setClickable(true);
        busy.addView(new ProgressBar(this), new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));
        busy.setVisibility(View.GONE);
        stage.addView(busy, -1, -1);
        setContentView(stage);
        reload();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("dir", dir.getPath());
    }

    private int dp(float v) { return Ui.dp(this, v); }

    // ---- Content ----

    private void reload() {
        items.clear();
        File[] all = dir.listFiles();
        String q = query.toLowerCase(Locale.ROOT);
        List<File> folders = new ArrayList<>(), files = new ArrayList<>();
        if (all != null) for (File f : all) {
            if (f.getName().startsWith(".")) continue;
            if (!q.isEmpty() && !f.getName().toLowerCase(Locale.ROOT).contains(q)) continue;
            (f.isDirectory() ? folders : files).add(f);
        }
        Comparator<File> byName = (a, b) -> a.getName().compareToIgnoreCase(b.getName());
        folders.sort(byName);
        files.sort(byName);
        items.addAll(folders);
        items.addAll(files);
        picked.retainAll(items);
        header = null;
        empty.setText(!items.isEmpty() ? "" : !q.isEmpty() ? "Nada coincide con la búsqueda"
                : "Esta carpeta está vacía.\nToca + para importar archivos o crear una carpeta.");
        buttons();
        adapter.notifyDataSetChanged();
    }

    private String title() { return dir.equals(ROOT) ? "Archivador" : dir.getName(); }

    private View headerView() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        String text = selecting ? picked.size() + (picked.size() == 1 ? " seleccionado" : " seleccionados") : title();
        box.addView(Ui.text(this, text, 34, Look.text(), Gravity.CENTER), new LinearLayout.LayoutParams(-1, dp(160)));
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(dp(8), 0, dp(8), 0);
        actions.addView(Ui.icon(this, R.drawable.ic_back, this::back), dp(52), dp(52));
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        if (selecting) {
            TextView cancel = Ui.text(this, "Cancelar", 17, Look.text(), Gravity.CENTER);
            cancel.setTypeface(Typeface.DEFAULT_BOLD);
            cancel.setPadding(dp(16), dp(10), dp(16), dp(10));
            cancel.setOnClickListener(v -> { selecting = false; picked.clear(); reload(); });
            actions.addView(cancel);
        } else {
            actions.addView(Ui.icon(this, R.drawable.ic_search, () ->
                    Util.ask(this, "Buscar", query, s -> { query = s; reload(); })), dp(52), dp(52));
            actions.addView(Ui.icon(this, R.drawable.ic_add, this::addMenu), dp(52), dp(52));
        }
        box.addView(actions, new LinearLayout.LayoutParams(-1, dp(56)));
        if (!query.isEmpty() && !selecting) {
            TextView clear = Ui.text(this, "✕  Quitar búsqueda: " + query, 14, Ui.BLUE, Gravity.CENTER);
            clear.setPadding(0, dp(10), 0, dp(10));
            clear.setOnClickListener(v -> { query = ""; reload(); });
            box.addView(clear);
        }
        return box;
    }

    private static String ext(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        return dot < 0 ? "" : n.substring(dot + 1);
    }

    private int iconFor(File f) {
        if (f.isDirectory()) return R.drawable.ic_folder;
        String m = ArchiveProvider.mime(f);
        if (m.startsWith("image/")) return R.drawable.ic_photos;
        if (m.startsWith("video/")) return R.drawable.ic_video;
        if (m.startsWith("audio/")) return R.drawable.ic_audio;
        if (m.equals("application/pdf") || m.startsWith("text/") || ext(f).matches("docx?|xlsx?|pptx?|odt|txt"))
            return R.drawable.ic_note;
        return R.drawable.ic_file;
    }

    private int colorFor(File f) {
        if (f.isDirectory()) return 0xFFF0A93B;
        int icon = iconFor(f);
        return icon == R.drawable.ic_photos ? 0xFF4CBB50 : icon == R.drawable.ic_video ? 0xFFEF5A6F
                : icon == R.drawable.ic_audio ? 0xFF9C5BE8 : icon == R.drawable.ic_note ? 0xFF4A9BFF : 0xFF8E8E93;
    }

    private View row(File f) {
        boolean on = picked.contains(f);
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(16), dp(12), dp(16), dp(12));
        line.setBackground(Ui.round(this, on ? 0x554A9BFF : Look.card(), 18));
        ImageView i = new ImageView(this);
        i.setImageResource(iconFor(f));
        i.setColorFilter(Color.WHITE);
        i.setPadding(dp(8), dp(8), dp(8), dp(8));
        i.setBackground(Ui.round(this, colorFor(f), 20));
        line.addView(i, dp(40), dp(40));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(16), 0, dp(8), 0);
        TextView name = Ui.text(this, f.getName(), 16, Look.text(), Gravity.START);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        words.addView(name);
        String detail;
        if (f.isDirectory()) {
            String[] n = f.list();
            int count = n == null ? 0 : n.length;
            detail = count == 1 ? "1 elemento" : count + " elementos";
        } else detail = Formatter.formatFileSize(this, f.length()) + "  ·  "
                + DateFormat.format("d MMM yyyy", f.lastModified());
        words.addView(Ui.text(this, detail, 13, 0xFF999999, Gravity.START));
        line.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        if (selecting) line.addView(Ui.text(this, on ? "✓" : "○", 20, on ? Ui.BLUE : 0xFF999999, Gravity.CENTER));
        line.setOnClickListener(v -> tap(f));
        line.setOnLongClickListener(v -> { selecting = true; tap(f); return true; });
        FrameLayout outer = new FrameLayout(this);
        outer.setPadding(dp(12), dp(4), dp(12), dp(4));
        outer.addView(line, -1, -2);
        return outer;
    }

    private void tap(File f) {
        if (selecting) {
            if (!picked.remove(f)) picked.add(f);
            header = null;
            buttons();
            adapter.notifyDataSetChanged();
        } else if (f.isDirectory()) {
            dir = f;
            query = "";
            reload();
            list.setSelection(0);
        } else open(f);
    }

    private void open(File f) {
        if (Util.isMedia(f)) {
            List<File> around = new ArrayList<>();
            for (File x : items) if (Util.isMedia(x)) around.add(x);
            ViewerActivity.sequence = around;
            startActivity(new Intent(this, ViewerActivity.class).putExtra("path", f.getPath()));
            return;
        }
        Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(ArchiveProvider.uri(f), ArchiveProvider.mime(f))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(view);
        } catch (ActivityNotFoundException e) {
            Util.toast(this, "No hay una app para abrir este archivo");
        }
    }

    // ---- Adding ----

    private void addMenu() {
        new AlertDialog.Builder(this).setItems(new String[]{"Importar archivos", "Nueva carpeta"}, (d, i) -> {
            if (i == 0) {
                Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(pick, PICK);
            } else Util.ask(this, "Nueva carpeta", "En «" + title() + "»", "Nombre de la carpeta", "Crear", "", s -> {
                File n = new File(dir, s);
                if (n.exists() || !n.mkdirs()) Util.toast(this, "No se pudo crear (¿ya existe?)");
                reload();
            });
        }).show();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request != PICK || result != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            ClipData clip = data.getClipData();
            for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
        } else if (data.getData() != null) uris.add(data.getData());
        if (uris.isEmpty()) return;
        final File target = dir;
        busy.setVisibility(View.VISIBLE);
        new Thread(() -> {
            int failed = 0;
            for (Uri u : uris) if (!copy(u, target)) failed++;
            final int bad = failed;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                busy.setVisibility(View.GONE);
                Util.toast(this, bad > 0 ? "No se pudieron importar: " + bad
                        : uris.size() == 1 ? "Archivo importado" : uris.size() + " archivos importados");
                reload();
            });
        }).start();
    }

    private boolean copy(Uri u, File into) {
        String name = "archivo";
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
        } catch (RuntimeException ignored) { }
        name = name.replace('/', '_');
        if (name.startsWith(".")) name = "_" + name;
        File out = Util.unique(into, name);
        try (InputStream in = getContentResolver().openInputStream(u); OutputStream o = new FileOutputStream(out)) {
            if (in == null) return false;
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
            return true;
        } catch (IOException | RuntimeException e) {
            out.delete();
            return false;
        }
    }

    // ---- Selection ----

    private void buttons() {
        bar.removeAllViews();
        bar.setVisibility(selecting ? View.VISIBLE : View.GONE);
        if (!selecting) return;
        boolean files = true;
        for (File f : picked) if (f.isDirectory()) files = false;
        if (files) action("Enviar", R.drawable.ic_send, this::share);
        action("Mover", R.drawable.ic_move, this::move);
        if (picked.size() == 1) action("Renombrar", R.drawable.ic_edit, this::rename);
        action("Borrar", R.drawable.ic_trash, () -> Util.confirm(this,
                "¿Eliminar para siempre lo seleccionado, incluido el contenido de las carpetas?", () -> {
                    for (File f : picked) deleteAll(f);
                    selecting = false;
                    picked.clear();
                    reload();
                }));
    }

    private void action(String name, int icon, Runnable run) {
        TextView t = Ui.text(this, name, 13, Look.text(), Gravity.CENTER);
        t.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        t.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(Look.text()));
        t.setPadding(0, dp(8), 0, dp(4));
        t.setAlpha(picked.isEmpty() ? 0.4f : 1f);
        t.setOnClickListener(v -> { if (!picked.isEmpty()) run.run(); });
        bar.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private static void deleteAll(File f) {
        File[] all = f.listFiles();
        if (all != null) for (File c : all) deleteAll(c);
        f.delete();
    }

    private void share() {
        ArrayList<Uri> uris = new ArrayList<>();
        for (File f : picked) uris.add(ArchiveProvider.uri(f));
        Intent send = new Intent(uris.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE).setType("*/*");
        if (uris.size() == 1) send.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        ClipData clip = ClipData.newRawUri("", uris.get(0));
        for (int i = 1; i < uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
        send.setClipData(clip);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, "Enviar"));
    }

    private void rename() {
        File f = picked.iterator().next();
        String full = f.getName();
        int dot = f.isFile() ? full.lastIndexOf('.') : -1;
        String suffix = dot > 0 ? full.substring(dot) : "";
        Util.ask(this, "Renombrar", dot > 0 ? full.substring(0, dot) : full, s -> {
            File n = new File(f.getParentFile(), s + suffix);
            if (n.exists() || !f.renameTo(n)) Util.toast(this, "No se pudo renombrar");
            selecting = false;
            picked.clear();
            reload();
        });
    }

    /** Folders of the archive a selection can be moved into. */
    private void move() {
        List<File> targets = new ArrayList<>();
        targets.add(ROOT);
        collect(ROOT, targets);
        targets.removeIf(t -> {
            for (File f : picked) {
                if (f.equals(t) || f.equals(t.getParentFile())) return true; // itself, or already there
                if (f.isDirectory() && (t.getPath() + "/").startsWith(f.getPath() + "/")) return true;
            }
            return false;
        });
        if (targets.isEmpty()) {
            Util.toast(this, "No hay otra carpeta a la que mover");
            return;
        }
        String[] names = new String[targets.size()];
        for (int i = 0; i < names.length; i++) {
            String rel = targets.get(i).equals(ROOT) ? "" : targets.get(i).getPath().substring(ROOT.getPath().length() + 1);
            names[i] = rel.isEmpty() ? "📁 Archivador" : "📁 " + rel.replace("/", "  ›  ");
        }
        new AlertDialog.Builder(this).setTitle("Mover a…").setItems(names, (d, i) -> {
            int failed = 0;
            for (File f : picked) if (!f.renameTo(Util.unique(targets.get(i), f.getName()))) failed++;
            if (failed > 0) Util.toast(this, "No se pudieron mover: " + failed);
            selecting = false;
            picked.clear();
            reload();
        }).setNegativeButton("Cancelar", null).show();
    }

    private static void collect(File dir, List<File> out) {
        File[] all = dir.listFiles();
        if (all == null) return;
        Arrays.sort(all, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File f : all) if (f.isDirectory() && !f.getName().startsWith(".")) {
            out.add(f);
            collect(f, out);
        }
    }

    // ---- Navigation ----

    private void back() {
        if (selecting) { selecting = false; picked.clear(); reload(); }
        else if (!query.isEmpty()) { query = ""; reload(); }
        else if (!dir.equals(ROOT)) { dir = dir.getParentFile(); reload(); }
        else finish();
    }

    @Override public void onBackPressed() { back(); }

    @Override protected void onResume() {
        super.onResume();
        if (adapter != null) reload(); // files may have been deleted from the viewer
    }
}
