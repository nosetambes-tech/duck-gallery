package com.duck.gallery;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Lets another app ask for a photo or video: pick an album, then tap what to send back. */
public class PickActivity extends Activity {
    private boolean multiple, onlyImages, onlyVideos;
    private final Set<File> picked = new LinkedHashSet<>();
    private final List<File> shown = new ArrayList<>();
    private FrameLayout root;
    private TextView done, title;
    private BaseAdapter adapter;
    private boolean grid;

    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        Intent in = getIntent();
        multiple = in.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false);
        String type = in.getType() == null ? "" : in.getType();
        onlyImages = type.startsWith("image/");
        onlyVideos = type.startsWith("video/");
        root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        setContentView(root);
        waiting();
        chooseAlbum();
    }

    private void waiting() {
        root.removeAllViews();
        grid = false;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        TextView t = Ui.text(this, "Elige las fotos que quieres enviar", 17, Look.text(), Gravity.CENTER);
        t.setPadding(dp(30), 0, dp(30), dp(18));
        box.addView(t);
        TextView go = Ui.text(this, "Elegir álbum", 16, Color.WHITE, Gravity.CENTER);
        go.setTypeface(Typeface.DEFAULT_BOLD);
        go.setBackground(Ui.round(this, Ui.BLUE, 26));
        go.setOnClickListener(v -> chooseAlbum());
        box.addView(go, dp(190), dp(52));
        TextView no = Ui.text(this, "Cancelar", 15, 0xFF999999, Gravity.CENTER);
        no.setOnClickListener(v -> finish());
        box.addView(no, dp(190), dp(48));
        root.addView(box, -1, -1);
    }

    private void chooseAlbum() {
        MovePicker.pick(this, "Elige un álbum", this::showAlbum);
    }

    private void showAlbum(File dir) {
        shown.clear();
        for (File f : Util.media(dir)) {
            if (PhotoLock.is(f)) continue;
            boolean v = Util.isVideo(f);
            if (onlyImages && v) continue;
            if (onlyVideos && !v) continue;
            shown.add(f);
        }
        root.removeAllViews();
        grid = true;
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        root.addView(page, -1, -1);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(16), dp(12), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, this::waitingAgain), dp(48), dp(48));
        title = Ui.text(this, dir.getName(), 20, Look.text(), Gravity.START);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setPadding(dp(6), 0, dp(6), 0);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        if (multiple) {
            TextView all = Ui.text(this, "Todas", 15, Look.text(), Gravity.CENTER);
            all.setTypeface(Typeface.DEFAULT_BOLD);
            all.setBackground(Ui.round(this, Look.card(), 20));
            all.setPadding(dp(16), 0, dp(16), 0);
            all.setOnClickListener(v -> {
                if (picked.size() == shown.size()) picked.clear(); else picked.addAll(shown);
                done.setText(picked.isEmpty() ? "Listo" : "Listo (" + picked.size() + ")");
                adapter.notifyDataSetChanged();
            });
            LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-2, dp(40));
            al.rightMargin = dp(8);
            top.addView(all, al);
        }
        done = Ui.text(this, "Listo", 15, Color.WHITE, Gravity.CENTER);
        done.setTypeface(Typeface.DEFAULT_BOLD);
        done.setBackground(Ui.round(this, Ui.BLUE, 20));
        done.setPadding(dp(18), 0, dp(18), 0);
        done.setOnClickListener(v -> finishWith(new ArrayList<>(picked)));
        done.setVisibility(multiple ? View.VISIBLE : View.GONE);
        top.addView(done, -2, dp(40));
        page.addView(top, -1, dp(72));
        GridView g = new GridView(this);
        g.setNumColumns(3);
        g.setHorizontalSpacing(dp(3));
        g.setVerticalSpacing(dp(3));
        g.setPadding(dp(3), dp(3), dp(3), dp(3));
        g.setClipToPadding(false);
        final int side = (getResources().getDisplayMetrics().widthPixels - dp(12)) / 3;
        adapter = new BaseAdapter() {
            public int getCount() { return shown.size(); }
            public Object getItem(int i) { return shown.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup p) {
                File f = shown.get(i);
                FrameLayout cell = new FrameLayout(PickActivity.this);
                cell.setLayoutParams(new AbsListView.LayoutParams(side, side));
                ImageView im = new ImageView(PickActivity.this);
                im.setScaleType(ImageView.ScaleType.CENTER_CROP);
                im.setBackgroundColor(Look.card());
                cell.addView(im, -1, -1);
                Thumbs.load(im, f, f.lastModified(), side);
                if (Util.isVideo(f)) {
                    TextView v = Ui.text(PickActivity.this, "▶", 14, Color.WHITE, Gravity.CENTER);
                    cell.addView(v, new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.BOTTOM | Gravity.START));
                }
                if (picked.contains(f)) {
                    View shade = new View(PickActivity.this);
                    shade.setBackgroundColor(0x664A9BFF);
                    cell.addView(shade, -1, -1);
                    TextView ck = Ui.text(PickActivity.this, "✓", 16, Color.WHITE, Gravity.CENTER);
                    ck.setBackground(Ui.round(PickActivity.this, Ui.BLUE, 12));
                    cell.addView(ck, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP | Gravity.END));
                }
                return cell;
            }
        };
        g.setAdapter(adapter);
        g.setOnItemClickListener((p, v, i, id) -> {
            File f = shown.get(i);
            if (!multiple) { List<File> one = new ArrayList<>(); one.add(f); finishWith(one); return; }
            if (!picked.remove(f)) picked.add(f);
            done.setText("Listo (" + picked.size() + ")");
            adapter.notifyDataSetChanged();
        });
        if (shown.isEmpty()) {
            TextView none = Ui.text(this, "Este álbum no tiene fotos para elegir", 15, 0xFF999999, Gravity.CENTER);
            none.setPadding(dp(30), dp(60), dp(30), 0);
            page.addView(none);
        }
        page.addView(g, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void waitingAgain() { waiting(); chooseAlbum(); }

    private void finishWith(List<File> files) {
        if (files.isEmpty()) { Util.toast(this, "Toca las fotos que quieres enviar"); return; }
        Intent out = new Intent();
        Uri first = ArchiveProvider.uri(files.get(0));
        out.setData(first);
        ClipData clip = ClipData.newRawUri("Fotos", first);
        for (int i = 1; i < files.size(); i++) clip.addItem(new ClipData.Item(ArchiveProvider.uri(files.get(i))));
        out.setClipData(clip);
        out.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        String[] paths = new String[files.size()];
        for (int i = 0; i < paths.length; i++) paths[i] = files.get(i).getPath();
        out.putExtra("paths", paths);
        setResult(RESULT_OK, out);
        finish();
    }

    @Override public void onBackPressed() {
        if (grid) waitingAgain(); else { setResult(RESULT_CANCELED); finish(); }
    }
}
