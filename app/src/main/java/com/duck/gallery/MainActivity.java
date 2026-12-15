package com.duck.gallery;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private File dir; // null = home
    private final List<File> items = new ArrayList<>();
    private final Set<File> selected = new LinkedHashSet<>();
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final LruCache<String, Bitmap> cache =
            new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 6)) {
                @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
            };
    private TextView title;
    private LinearLayout bar;
    private GridView grid;
    private BaseAdapter adapter;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null && state.getString("dir") != null) dir = new File(state.getString("dir"));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(8), dp(8), dp(8), dp(8));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.duck);
        head.addView(logo, dp(56), dp(56));
        title = new TextView(this);
        title.setTextSize(22);
        title.setTextColor(Color.WHITE);
        head.addView(title);
        root.addView(head);

        grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(dp(4));
        grid.setVerticalSpacing(dp(4));
        adapter = new Cells();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, i, id) -> tap(items.get(i)));
        grid.setOnItemLongClickListener((p, v, i, id) -> {
            if (dir != null) toggle(items.get(i));
            return true;
        });
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));

        bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        root.addView(bar);
        setContentView(root);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (dir != null) out.putString("dir", dir.getPath());
    }

    @Override protected void onResume() {
        super.onResume();
        if (allowed()) refresh(); else askPermission();
    }

    private boolean allowed() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void askPermission() {
        title.setText("Duck Gallery");
        bar.removeAllViews();
        bar.addView(Util.button(this, "Dar permiso para ver tus fotos", () -> {
            if (Build.VERSION.SDK_INT >= 30) {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } else requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        }));
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (allowed()) refresh();
    }

    private void refresh() {
        Util.ALBUMS.mkdirs();
        if (dir != null && !dir.isDirectory()) dir = null;
        items.clear();
        if (dir == null) {
            items.add(Util.ALBUMS);
            for (String n : new String[]{"DCIM", "Pictures", "Download"}) {
                File f = new File(Util.ROOT, n);
                if (f.isDirectory()) items.add(f);
            }
        } else {
            items.addAll(Util.folders(dir));
            items.addAll(Util.images(dir));
        }
        selected.retainAll(items);
        title.setText(dir == null ? "Duck Gallery" : name(dir));
        buttons();
        adapter.notifyDataSetChanged();
    }

    private String name(File f) {
        if (f.equals(Util.ALBUMS)) return "Mis álbumes";
        if (dir == null || f.equals(dir)) {
            if (f.getName().equals("DCIM")) return "Cámara";
            if (f.getName().equals("Pictures")) return "Imágenes";
            if (f.getName().equals("Download")) return "Descargas";
        }
        return f.getName();
    }

    private void buttons() {
        bar.removeAllViews();
        if (dir == null) return;
        if (selected.isEmpty()) {
            bar.addView(Util.button(this, "Atrás", this::up));
            bar.addView(Util.button(this, "+ Álbum", () -> Util.ask(this, "Nuevo álbum", "", s -> {
                File n = new File(dir, s);
                if (n.exists() || !n.mkdirs()) Util.toast(this, "No se pudo crear (¿ya existe?)");
                refresh();
            })));
        } else {
            bar.addView(Util.button(this, "Mover (" + selected.size() + ")", () ->
                    Util.pickFolder(this, Util.ROOT, dest -> {
                        int failed = 0;
                        for (File f : selected) if (!Util.move(this, f, dest)) failed++;
                        if (failed > 0) Util.toast(this, "No se pudieron mover: " + failed);
                        selected.clear();
                        refresh();
                    })));
            if (selected.size() == 1) bar.addView(Util.button(this, "Renombrar", this::rename));
            bar.addView(Util.button(this, "Borrar", () ->
                    Util.confirm(this, "¿Borrar para siempre lo seleccionado, incluidas las fotos dentro de los álbumes?", () -> {
                        for (File f : selected) Util.delete(this, f);
                        selected.clear();
                        refresh();
                    })));
            bar.addView(Util.button(this, "✕", () -> { selected.clear(); refresh(); }));
        }
    }

    private void rename() {
        File f = selected.iterator().next();
        String full = f.getName();
        int dot = f.isFile() ? full.lastIndexOf('.') : -1;
        String ext = dot > 0 ? full.substring(dot) : "";
        Util.ask(this, "Renombrar", dot > 0 ? full.substring(0, dot) : full, s -> {
            File n = new File(f.getParentFile(), s + ext);
            if (n.exists() || !f.renameTo(n)) Util.toast(this, "No se pudo renombrar");
            else if (n.isFile()) Util.scan(this, f, n);
            else {
                for (File img : Util.images(n)) Util.scan(this, new File(f, img.getName()), img);
            }
            selected.clear();
            refresh();
        });
    }

    private void toggle(File f) {
        // Base folders (home entries) can't be selected; only what is inside them.
        if (f.equals(Util.ALBUMS)) return;
        if (!selected.remove(f)) selected.add(f);
        buttons();
        adapter.notifyDataSetChanged();
    }

    private void tap(File f) {
        if (!selected.isEmpty()) toggle(f);
        else if (f.isDirectory()) { dir = f; refresh(); grid.setSelection(0); }
        else startActivity(new Intent(this, ViewerActivity.class).putExtra("path", f.getPath()));
    }

    private void up() {
        selected.clear();
        File parent = dir.getParentFile();
        boolean top = dir.equals(Util.ALBUMS) || parent.equals(Util.ROOT);
        dir = top ? null : parent;
        refresh();
    }

    @Override public void onBackPressed() {
        if (!selected.isEmpty()) { selected.clear(); refresh(); }
        else if (dir != null) up();
        else super.onBackPressed();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private class Cells extends BaseAdapter {
        public int getCount() { return items.size(); }
        public Object getItem(int i) { return items.get(i); }
        public long getItemId(int i) { return i; }

        public View getView(int i, View old, ViewGroup parent) {
            int size = (getResources().getDisplayMetrics().widthPixels - dp(8)) / 3;
            FrameLayout cell = new FrameLayout(MainActivity.this);
            cell.setLayoutParams(new AbsListView.LayoutParams(-1, size));
            File f = items.get(i);
            ImageView image = new ImageView(MainActivity.this);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cell.addView(image, -1, -1);
            if (f.isDirectory()) {
                TextView t = new TextView(MainActivity.this);
                t.setText("📁\n" + name(f));
                t.setTextSize(16);
                t.setTextColor(Color.WHITE);
                t.setGravity(Gravity.CENTER);
                t.setBackgroundColor(0xFF222222);
                cell.addView(t, -1, -1);
            } else {
                String key = f.getPath() + f.lastModified();
                Bitmap b = cache.get(key);
                image.setTag(key);
                if (b != null) image.setImageBitmap(b);
                else pool.execute(() -> {
                    Bitmap t = Util.load(f, 400);
                    if (t == null) return;
                    cache.put(key, t);
                    image.post(() -> { if (key.equals(image.getTag())) image.setImageBitmap(t); });
                });
            }
            if (selected.contains(f)) {
                TextView mark = new TextView(MainActivity.this);
                mark.setText("✔");
                mark.setTextSize(32);
                mark.setTextColor(0xFFFFD54F);
                mark.setGravity(Gravity.CENTER);
                mark.setBackgroundColor(0x99000000);
                cell.addView(mark, -1, -1);
            }
            return cell;
        }
    }

    @Override protected void onDestroy() {
        pool.shutdownNow();
        super.onDestroy();
    }
}
