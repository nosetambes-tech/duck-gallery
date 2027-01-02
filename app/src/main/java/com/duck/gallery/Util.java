package com.duck.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.*;
import android.content.Context;
import android.graphics.*;
import android.media.ExifInterface;
import android.media.MediaScannerConnection;
import android.media.ThumbnailUtils;
import android.provider.MediaStore;
import android.os.Environment;
import android.text.InputType;
import android.widget.*;
import java.io.*;
import java.util.*;

final class Util {
    static final File ROOT = Environment.getExternalStorageDirectory();
    static final File ALBUMS = new File(ROOT, "Pictures/DuckGallery");

    interface TextAction { void run(String text); }
    interface FolderAction { void run(File folder); }

    private static boolean ends(File f, String... exts) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        if (n.endsWith(".avt") || n.endsWith(".del")) n = Vault.nameOf(f).toLowerCase(Locale.ROOT);
        for (String e : exts) if (n.endsWith(e)) return true;
        return false;
    }

    static boolean isVideo(File f) { return ends(f, ".mp4", ".mkv", ".webm", ".3gp", ".mov", ".avi"); }
    static boolean isGif(File f) { return ends(f, ".gif"); }

    /** A photo, GIF or video. */
    static boolean isMedia(File f) { return isMediaName(f.getName()) && f.isFile(); }

    static boolean isMediaName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.startsWith(".")) return false;
        for (String e : MEDIA) if (n.endsWith(e)) return true;
        return false;
    }

    private static final String[] MEDIA = {".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif",
            ".mp4", ".mkv", ".webm", ".3gp", ".mov", ".avi", ".lck"};

    static List<File> folders(File dir) {
        List<File> out = new ArrayList<>();
        File[] all = dir.listFiles();
        if (all != null) for (File f : all)
            if (f.isDirectory() && !f.getName().startsWith(".") && !f.equals(new File(ROOT, "Android"))) out.add(f);
        out.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return out;
    }

    static List<File> media(File dir) {
        List<File> out = new ArrayList<>();
        File[] all = dir.listFiles();
        if (all == null) return out;
        for (File f : all) if (isMedia(f)) out.add(f);
        // One stat per file instead of two per comparison.
        Map<File, Long> time = new HashMap<>();
        for (File f : out) time.put(f, f.lastModified());
        out.sort((a, b) -> Long.compare(time.get(b), time.get(a)));
        return out;
    }

    /** Never overwrite: adds (1), (2)... when the name is taken. */
    static File unique(File dir, String name) {
        File f = new File(dir, name);
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; f.exists(); i++) f = new File(dir, base + " (" + i + ")" + ext);
        return f;
    }

    static void scan(Context c, File... files) {
        Library.stale = true;
        Library.exact = true; // the media index may lag behind a change we just made
        String[] paths = new String[files.length];
        for (int i = 0; i < files.length; i++) paths[i] = files[i].getAbsolutePath();
        MediaScannerConnection.scanFile(c.getApplicationContext(), paths, null, null);
    }

    private static void collect(File f, List<File> out) {
        if (f.isDirectory()) {
            File[] all = f.listFiles();
            if (all != null) for (File c : all) collect(c, out);
        } else out.add(f);
    }

    /** Deletes a file or folder; clears the read-only flag and retries when the first try fails. */
    static boolean forceDelete(File f) {
        if (f.isDirectory()) {
            File[] all = f.listFiles();
            if (all != null) for (File c : all) forceDelete(c);
        }
        if (f.delete() || !f.exists()) return true;
        f.setWritable(true, false);
        File p = f.getParentFile();
        if (p != null) p.setWritable(true, false);
        return f.delete() || !f.exists();
    }

    private static boolean copyTree(File from, File to) {
        try {
            if (from.isDirectory()) {
                if (!to.exists() && !to.mkdirs()) return false;
                File[] all = from.listFiles();
                if (all != null) for (File c : all) if (!copyTree(c, new File(to, c.getName()))) return false;
                return true;
            }
            try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
                byte[] b = new byte[1 << 16];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
            }
            to.setLastModified(from.lastModified());
            return true;
        } catch (IOException | RuntimeException e) { return false; }
    }

    /** Rename, or copy then delete when the rename fails (another storage volume, for example). */
    static boolean rename(File src, File target) {
        if (src.renameTo(target)) return true;
        if (!src.exists() || target.exists()) return false;
        if (copyTree(src, target) && forceDelete(src)) return true;
        forceDelete(target); // do not leave a half copy behind
        return false;
    }

    /** System folders (DCIM, Pictures…) cannot be moved themselves, so their photos and sub-albums are moved instead. */
    static int moveContents(Context c, File src, File destDir) {
        File[] all = src.listFiles();
        if (all == null) return 0;
        if (!destDir.isDirectory() && !destDir.mkdirs()) return all.length;
        int failed = 0;
        for (File child : all) {
            if (child.equals(destDir)) continue;
            if ((child.isDirectory() || isMedia(child)) && !move(c, child, destDir)) failed++;
        }
        return failed;
    }

    static boolean move(Context c, File src, File destDir) {
        if (src.isDirectory() && Library.isProtected(src)) return src.equals(destDir) || moveContents(c, src, destDir) == 0;
        if (destDir.equals(src.getParentFile())) return true;
        if (src.isDirectory() && (destDir.getAbsolutePath() + "/").startsWith(src.getAbsolutePath() + "/")) return false;
        List<File> old = new ArrayList<>();
        collect(src, old);
        File target = unique(destDir, src.getName());
        if (!rename(src, target)) return false;
        List<File> changed = new ArrayList<>(old);
        collect(target, changed);
        scan(c, changed.toArray(new File[0]));
        Store.moved(src, target);
        return true;
    }

    /** Sends photos and videos to the trash and removes the folders left empty. */
    static int delete(Context c, Collection<File> items) {
        List<File> files = new ArrayList<>(), dirs = new ArrayList<>();
        for (File f : items) gather(f, files, dirs);
        int failed = Store.trash(c, files);
        for (File d : dirs) if (!Library.isProtected(d)) d.delete(); // only succeeds when empty; system folders stay
        return failed;
    }

    private static void gather(File f, List<File> files, List<File> dirs) {
        if (f.isDirectory()) {
            File[] all = f.listFiles();
            if (all != null) for (File child : all)
                if (child.isDirectory() || isMedia(child)) gather(child, files, dirs);
            dirs.add(f); // children first
        } else files.add(f);
    }

    @SuppressWarnings("deprecation")
    static Bitmap load(File f, int maxSide) {
        if (Vault.inVault(f)) return Vault.decode(f, maxSide, false);
        if (isVideo(f)) return ThumbnailUtils.createVideoThumbnail(f.getPath(),
                MediaStore.Images.Thumbnails.MINI_KIND);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        o.inSampleSize = 1;
        while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > maxSide) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
        if (b == null) return null;
        return orient(b, f);
    }

    /** Small picture for grids: at least `side` pixels, 16-bit color for JPEG (half the memory). */
    @SuppressWarnings("deprecation")
    static Bitmap thumb(File f, int side) {
        if (Vault.inVault(f)) return Vault.decode(f, side, true);
        if (PhotoLock.is(f)) return PhotoLock.cover(f, side);
        Bitmap system = Index.thumb(f, side);
        if (system != null) return system;
        if (isVideo(f)) return ThumbnailUtils.createVideoThumbnail(f.getPath(),
                MediaStore.Images.Thumbnails.MINI_KIND);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        int big = Math.max(o.outWidth, o.outHeight), sample = 1;
        while (big / (sample * 2) >= side) sample *= 2;
        o.inJustDecodeBounds = false;
        o.inSampleSize = sample;
        String n = f.getName().toLowerCase(Locale.ROOT);
        boolean jpeg = n.endsWith(".jpg") || n.endsWith(".jpeg");
        if (jpeg) o.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
        if (b == null) return null;
        return jpeg || n.endsWith(".heic") ? orient(b, f) : b;
    }

    private static Bitmap orient(Bitmap b, File f) {
        Matrix m = new Matrix();
        try {
            switch (new ExifInterface(f.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                case 2: m.setScale(-1, 1); break;
                case 3: m.setRotate(180); break;
                case 4: m.setScale(1, -1); break;
                case 5: m.setRotate(90); m.postScale(-1, 1); break;
                case 6: m.setRotate(90); break;
                case 7: m.setRotate(-90); m.postScale(-1, 1); break;
                case 8: m.setRotate(-90); break;
                default: return b;
            }
        } catch (IOException e) { return b; }
        return Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
    }

    static void toast(Context c, String s) { Toast.makeText(c, s, Toast.LENGTH_SHORT).show(); }

    static Button button(Context c, String text, Runnable action) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    /** Rounded card that shows what is about to go to the trash (a big preview of the photo), with two buttons. */
    static void confirmTrash(Activity a, List<File> files, Runnable yes) {
        confirmTrash(a, files, "papelera", yes);
    }

    static void confirmTrash(Activity a, List<File> files, String where, Runnable yes) {
        if (files.isEmpty()) return;
        final float dp = a.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.round(a, Look.dialog(), 28));
        box.setPadding((int) (22 * dp), (int) (22 * dp), (int) (22 * dp), (int) (10 * dp));
        int n = files.size();
        boolean photos = true;
        for (File f : files) if (!isMedia(f)) photos = false;
        String what = n == 1 ? (photos ? (isVideo(files.get(0)) ? "este video" : "esta foto") : "este archivo")
                : "estos " + n + (photos ? " elementos" : " archivos");
        TextView head = Ui.text(a, "¿Mover " + what + " a la " + where + "?", 19, Look.text(), Gravity.START);
        head.setTypeface(Look.bold());
        box.addView(head);
        TextView sub = Ui.text(a, "Podrás recuperarlo desde la papelera.", 13, 0xFF999999, Gravity.START);
        sub.setPadding(0, (int) (6 * dp), 0, (int) (14 * dp));
        box.addView(sub);
        if (photos) {
            if (n == 1) {
                ImageView im = new ImageView(a);
                im.setScaleType(ImageView.ScaleType.CENTER_CROP);
                im.setClipToOutline(true);
                im.setBackground(Ui.round(a, Look.card(), 18));
                Thumbs.load(im, files.get(0), files.get(0).lastModified(), (int) (260 * dp));
                box.addView(im, new LinearLayout.LayoutParams(-1, (int) (210 * dp)));
            } else {
                LinearLayout row = new LinearLayout(a);
                row.setGravity(Gravity.CENTER);
                int shown = Math.min(3, n);
                for (int i = 0; i < shown; i++) {
                    FrameLayout cell = new FrameLayout(a);
                    ImageView im = new ImageView(a);
                    im.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    im.setClipToOutline(true);
                    im.setBackground(Ui.round(a, Look.card(), 16));
                    Thumbs.load(im, files.get(i), files.get(i).lastModified(), (int) (160 * dp));
                    cell.addView(im, -1, -1);
                    if (i == shown - 1 && n > shown) {
                        TextView more = Ui.text(a, "+" + (n - shown + 1), 22, 0xFFFFFFFF, Gravity.CENTER);
                        more.setTypeface(Look.bold());
                        more.setBackground(Ui.round(a, 0x99000000, 16));
                        cell.addView(more, -1, -1);
                    }
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, (int) (100 * dp), 1);
                    lp.setMargins((int) (3 * dp), 0, (int) (3 * dp), 0);
                    row.addView(cell, lp);
                }
                box.addView(row);
            }
        }
        LinearLayout buttons = new LinearLayout(a);
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        buttons.setPadding(0, (int) (14 * dp), 0, 0);
        Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        TextView no = Ui.text(a, "Cancelar", 16, Look.text(), Gravity.CENTER);
        no.setPadding((int) (18 * dp), 0, (int) (18 * dp), 0);
        no.setOnClickListener(v -> d.dismiss());
        TextView ok = Ui.text(a, "Mover", 16, 0xFFFFFFFF, Gravity.CENTER);
        ok.setTypeface(Look.bold());
        ok.setBackground(Ui.round(a, Ui.BLUE, 22));
        ok.setPadding((int) (22 * dp), 0, (int) (22 * dp), 0);
        ok.setOnClickListener(v -> { d.dismiss(); yes.run(); });
        buttons.addView(no, -2, (int) (46 * dp));
        buttons.addView(ok, -2, (int) (46 * dp));
        box.addView(buttons);
        d.setContentView(box);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        d.show();
        w.setLayout(a.getResources().getDisplayMetrics().widthPixels - (int) (40 * dp), -2);
    }

    static void confirm(Activity a, String message, Runnable yes) {
        new Dlg(a).setMessage(message)
                .setPositiveButton("Sí", (d, w) -> yes.run())
                .setNegativeButton("Cancelar", null).show();
    }

    static void ask(Activity a, String title, String initial, TextAction action) {
        ask(a, title, null, "Nombre", "Aceptar", initial, action);
    }

    /** Rounded dark dialog with a text field; the right button wakes up once there is a name. */
    static void ask(Activity a, String title, String detail, String hint, String accept,
                    String initial, TextAction action) {
        float dp = a.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Look.dialog());
        Look.style(bg, (int) (28 * dp));
        box.setBackground(bg);
        box.setPadding((int) (24 * dp), (int) (24 * dp), (int) (24 * dp), (int) (8 * dp));

        TextView head = new TextView(a);
        head.setText(title);
        head.setTextSize(20);
        head.setTypeface(Look.bold());
        head.setTextColor(Look.text());
        box.addView(head);
        if (detail != null) {
            TextView d = new TextView(a);
            d.setText(detail);
            d.setTextSize(14);
            d.setTextColor(Look.text());
            d.setPadding(0, (int) (8 * dp), 0, 0);
            box.addView(d);
        }
        EditText e = new EditText(a);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setSingleLine(true);
        e.setHint(hint);
        e.setText(initial);
        e.setSelection(e.length());
        e.setTextColor(Look.text());
        e.setHintTextColor(0xFF888888);
        e.setBackgroundTintList(ColorStateList.valueOf(Ui.BLUE));
        LinearLayout.LayoutParams field = new LinearLayout.LayoutParams(-1, -2);
        field.setMargins(0, (int) (18 * dp), 0, (int) (10 * dp));
        box.addView(e, field);

        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView cancel = choice(a, "Cancelar", Look.text());
        TextView ok = choice(a, accept, Ui.BLUE);
        View line = new View(a);
        line.setBackgroundColor(0x66888888);
        row.addView(cancel, new LinearLayout.LayoutParams(0, (int) (52 * dp), 1));
        row.addView(line, (int) dp, (int) (22 * dp));
        row.addView(ok, new LinearLayout.LayoutParams(0, (int) (52 * dp), 1));
        box.addView(row);

        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(box);
        Window w = dialog.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

        Runnable state = () -> {
            boolean ready = e.getText().toString().trim().length() > 0;
            ok.setEnabled(ready);
            ok.setAlpha(ready ? 1f : 0.4f);
        };
        e.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int x, int y, int z) { }
            public void onTextChanged(CharSequence s, int x, int y, int z) { state.run(); }
            public void afterTextChanged(Editable s) { }
        });
        state.run();
        cancel.setOnClickListener(v -> dialog.dismiss());
        ok.setOnClickListener(v -> {
            String s = e.getText().toString().trim();
            if (s.contains("/") || s.startsWith(".")) toast(a, "Nombre no válido");
            else {
                dialog.dismiss();
                action.run(s);
            }
        });
        dialog.show();
        w.setLayout((int) (a.getResources().getDisplayMetrics().widthPixels - 40 * dp), -2);
        e.requestFocus();
    }

    private static TextView choice(Activity a, String text, int color) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextSize(16);
        t.setTypeface(Look.bold());
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }
}
