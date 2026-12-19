package com.duck.gallery;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.*;

import java.io.File;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Photos that have their own password. Never shown in the gallery; opened here without screenshots or sharing. */
public class LockedActivity extends Activity {
    private final List<File> files = new ArrayList<>();
    private FrameLayout root;
    private BaseAdapter adapter;
    private TextView empty;
    private FrameLayout viewer;

    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(Look.background());
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        root.addView(page, -1, -1);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(20), dp(8), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, this::back), dp(48), dp(48));
        TextView t = Ui.text(this, "Fotos protegidas", 24, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(8), 0, 0, 0);
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        page.addView(top, -1, dp(76));
        TextView hint = Ui.text(this, "Cada foto tiene su propia contraseña. No se ve en la galería y no se puede compartir sin abrirla.", 13, 0xFF999999, Gravity.START);
        hint.setPadding(dp(20), 0, dp(20), dp(10));
        page.addView(hint);
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        adapter = new BaseAdapter() {
            public int getCount() { return files.size(); }
            public Object getItem(int i) { return files.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup p) {
                File f = files.get(i);
                LinearLayout r = new LinearLayout(LockedActivity.this);
                r.setGravity(Gravity.CENTER_VERTICAL);
                r.setPadding(dp(14), dp(12), dp(14), dp(12));
                r.setBackground(Ui.round(LockedActivity.this, Look.card(), 22));
                ImageView ic = new ImageView(LockedActivity.this);
                ic.setImageResource(R.drawable.ic_lock);
                ic.setColorFilter(Color.WHITE);
                ic.setPadding(dp(12), dp(12), dp(12), dp(12));
                ic.setBackground(Ui.round(LockedActivity.this, Ui.BLUE, 16));
                r.addView(ic, dp(48), dp(48));
                LinearLayout w = new LinearLayout(LockedActivity.this);
                w.setOrientation(LinearLayout.VERTICAL);
                w.setPadding(dp(14), 0, 0, 0);
                w.addView(Ui.text(LockedActivity.this, "Foto protegida " + (files.size() - i), 16, Look.text(), Gravity.START));
                w.addView(Ui.text(LockedActivity.this, Formatter.formatFileSize(LockedActivity.this, f.length()) + "  ·  "
                        + new java.text.SimpleDateFormat("d MMM yyyy, HH:mm", new Locale("es")).format(new Date(f.lastModified())), 12, 0xFF999999, Gravity.START));
                r.addView(w, new LinearLayout.LayoutParams(0, -2, 1));
                FrameLayout cell = new FrameLayout(LockedActivity.this);
                cell.setPadding(dp(12), dp(4), dp(12), dp(4));
                cell.addView(r, -1, -2);
                return cell;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, i, id) -> unlock(files.get(i), false));
        page.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        empty = Ui.text(this, "Aún no tienes fotos protegidas.\nAbre una foto y toca «Contraseña».", 15, 0xFF999999, Gravity.CENTER);
        empty.setPadding(dp(40), dp(140), dp(40), 0);
        root.addView(empty, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        setContentView(root);
        reload();
        String p = getIntent().getStringExtra("path");
        if (p != null) {
            single = new File(p);
            page.setVisibility(View.GONE);
            empty.setVisibility(View.GONE);
            if (single.isFile()) unlock(single, false); else finish();
        }
    }

    private File single;

    private void reload() {
        files.clear();
        files.addAll(PhotoLock.list());
        empty.setVisibility(files.isEmpty() ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
    }

    private void unlock(File f, boolean wrong) {
        if (PhotoLock.legacy(f)) {
            Work.password(this, wrong ? "Contraseña incorrecta" : "Contraseña de la foto", wrong, pw -> tryOpen(f, pw));
            return;
        }
        final int method = PhotoLock.method(f);
        final Dialog[] box = new Dialog[1];
        View input = SecretInput.create(this, method, code -> {
            if (box[0] != null) box[0].dismiss();
            tryOpen(f, code.toCharArray());
        });
        FrameLayout holder = new FrameLayout(this);
        holder.addView(input, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        box[0] = new Dlg(this).setTitle(wrong ? "Clave incorrecta" : "Foto protegida")
                .setMessage(wrong ? "Inténtalo otra vez (" + SecretInput.methodName(method).toLowerCase(new Locale("es")) + ")"
                        : "Escribe tu clave de " + SecretInput.methodName(method).toLowerCase(new Locale("es")))
                .setIcon(R.drawable.ic_lock).setView(holder).setCancelable(false)
                .setNegativeButton("Cancelar", (d, w) -> { if (single != null) finish(); })
                .show();
    }

    private void tryOpen(File f, char[] pw) {
        Util.toast(this, "Abriendo…");
        new Thread(() -> {
            try {
                PhotoLock.Opened o = PhotoLock.open(f, pw);
                runOnUiThread(() -> show(f, o, pw));
            } catch (Exception e) {
                runOnUiThread(() -> unlock(f, true));
            }
        }).start();
    }

    private void show(File f, PhotoLock.Opened o, char[] pw) {
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(o.data, 0, o.data.length, opt);
        int s = 1;
        while (Math.max(opt.outWidth, opt.outHeight) / s > 2400) s *= 2;
        opt = new BitmapFactory.Options();
        opt.inSampleSize = s;
        Bitmap bmp = BitmapFactory.decodeByteArray(o.data, 0, o.data.length, opt);
        if (bmp == null) { Util.toast(this, "No se pudo mostrar la foto"); return; }
        viewer = new FrameLayout(this);
        viewer.setBackgroundColor(Color.BLACK);
        ZoomImageView z = new ZoomImageView(this, null);
        z.setImageBitmap(bmp);
        viewer.addView(z, -1, -1);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setBackground(Ui.round(this, 0xCC222224, 30));
        bar.setPadding(dp(8), dp(4), dp(8), dp(4));
        bar.addView(action(R.drawable.ic_restore, "Quitar clave", () -> Util.confirm(this, "¿Quitar la contraseña y devolver la foto a su álbum?", () -> {
            try {
                PhotoLock.unlock(this, f, pw);
                Library.stale = true;
                Util.toast(this, "Clave quitada");
                closeViewer();
                reload();
                if (single != null) finish();
            } catch (Exception e) { Util.toast(this, "No se pudo devolver la foto"); }
        })), new LinearLayout.LayoutParams(dp(110), dp(58)));
        bar.addView(action(R.drawable.ic_trash, "Eliminar", () -> Util.confirm(this, "¿Eliminar para siempre esta foto protegida? No se puede recuperar.", () -> {
            f.delete();
            PhotoLock.forget(f);
            Library.stale = true;
            closeViewer();
            reload();
            if (single != null) finish();
        })), new LinearLayout.LayoutParams(dp(110), dp(58)));
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bl.bottomMargin = dp(20);
        viewer.addView(bar, bl);
        ImageView back = Ui.icon(this, R.drawable.ic_back, this::closeViewer);
        back.setBackground(Ui.round(this, 0x99000000, 24));
        FrameLayout.LayoutParams bk = new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP | Gravity.START);
        bk.setMargins(dp(10), dp(10), 0, 0);
        viewer.addView(back, bk);
        root.addView(viewer, -1, -1);
    }

    private View action(int icon, String label, Runnable run) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(Color.WHITE);
        l.addView(i, dp(26), dp(26));
        l.addView(Ui.text(this, label, 11, Color.WHITE, Gravity.CENTER));
        l.setOnClickListener(v -> run.run());
        return l;
    }

    private void closeViewer() {
        if (viewer != null) { root.removeView(viewer); viewer = null; }
    }

    private void back() {
        if (viewer != null) { closeViewer(); if (single != null) finish(); } else finish();
    }

    @Override public void onBackPressed() { back(); }
}
