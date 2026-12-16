package com.duck.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.*;

/** Windows and flows for compressed files and file operations, shared by every screen of the Archivador. */
final class ArchiveDialogs {
    private ArchiveDialogs() { }

    /** Passwords already given in this session, so they are not asked again for the same archive. */
    private static final Map<String, char[]> known = new HashMap<>();

    static char[] password(File arc) { return known.get(arc.getAbsolutePath()); }

    static void remember(File arc, char[] pw) { known.put(arc.getAbsolutePath(), pw); }

    // ---- Extracting ----

    /** Asks where to extract and does it. {@code sel} = paths inside the archive, null = everything. */
    static void extractMenu(Activity a, File arc, Collection<String> sel, Runnable after) {
        File here = arc.getParentFile();
        new Ui.Menu(a).title(sel == null ? "Extraer todo" : "Extraer selección")
                .add("Aquí", R.drawable.ic_extract, () -> extract(a, arc, sel, here, false, after))
                .add("En carpeta «" + Archives.baseName(arc.getName()) + "»", R.drawable.ic_folder,
                        () -> extract(a, arc, sel, here, true, after))
                .add("Elegir carpeta…", R.drawable.ic_move, () -> Pick.folder(a, here, "Extraer aquí",
                        f -> extract(a, arc, sel, f, false, after)))
                .show();
    }

    static void extract(Activity a, File arc, Collection<String> sel, File dest, boolean own, Runnable after) {
        extractWith(a, arc, sel, dest, own, after, false);
    }

    private static void extractWith(Activity a, File arc, Collection<String> sel, File dest, boolean own,
                                    Runnable after, boolean retry) {
        final List<File>[] made = new List[1];
        final char[] pw = known.get(arc.getAbsolutePath());
        Work.run(a, "Extrayendo…", p -> {
            File real = Archives.resolve(a, arc, p);
            made[0] = Archives.extract(real, pw, sel, dest, own, p);
        }, err -> {
            if (err == null) {
                if (made[0] != null && !made[0].isEmpty()) Util.scan(a, made[0].toArray(new File[0]));
                int n = made[0] == null ? 0 : made[0].size();
                Util.toast(a, "Listo: " + n + (n == 1 ? " archivo extraído" : " archivos extraídos"));
                if (after != null) after.run();
            } else if (err instanceof Archives.Password) {
                known.remove(arc.getAbsolutePath());
                Work.password(a, arc.getName(), ((Archives.Password) err).wrong, secret -> {
                    known.put(arc.getAbsolutePath(), secret);
                    extractWith(a, arc, sel, dest, own, after, true);
                });
            } else if (err instanceof Archives.Cancelled) {
                Util.toast(a, "Extracción cancelada");
                if (after != null) after.run();
            } else Work.say(a, "No se pudo extraer", Work.message(err));
        });
    }

    /** Reads the whole archive to find out whether it is damaged. */
    static void test(Activity a, File arc) {
        final int[] n = {0};
        Work.run(a, "Comprobando…", p -> {
            File real = Archives.resolve(a, arc, p);
            n[0] = Archives.test(real, known.get(arc.getAbsolutePath()), p);
        }, err -> {
            if (err == null) Work.say(a, "Archivo correcto", "No se encontraron errores.\n" + n[0] + " archivos comprobados.");
            else if (err instanceof Archives.Password) {
                Work.password(a, arc.getName(), ((Archives.Password) err).wrong, s -> { known.put(arc.getAbsolutePath(), s); test(a, arc); });
            } else if (err instanceof Archives.Cancelled) Util.toast(a, "Comprobación cancelada");
            else Work.say(a, "Hay un problema", Work.message(err));
        });
    }

    // ---- Compressing ----

    private static final String[] FORMATS = {Archives.ZIP, Archives.SEVEN, Archives.TAR, Archives.TGZ, Archives.TXZ};
    private static final String[] LEVELS = {"Sin compresión", "Rápida", "Normal", "Máxima"};

    private static View chips(Activity a, String[] labels, int[] sel, Runnable changed) {
        final float dp = a.getResources().getDisplayMetrics().density;
        HorizontalScrollView sv = new HorizontalScrollView(a);
        sv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(a);
        sv.addView(row);
        TextView[] all = new TextView[labels.length];
        Runnable paint = () -> {
            for (int i = 0; i < all.length; i++) {
                boolean on = i == sel[0];
                all[i].setBackground(Ui.round(a, on ? Ui.BLUE : Look.card(), 16));
                all[i].setTextColor(on ? Color.WHITE : Look.text());
            }
        };
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView t = Ui.text(a, labels[i], 14, Look.text(), Gravity.CENTER);
            t.setPadding((int) (14 * dp), (int) (9 * dp), (int) (14 * dp), (int) (9 * dp));
            t.setOnClickListener(v -> { sel[0] = idx; paint.run(); changed.run(); });
            all[i] = t;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMargins(0, 0, (int) (8 * dp), 0);
            row.addView(t, lp);
        }
        paint.run();
        return sv;
    }

    private static TextView label(Activity a, String s) {
        TextView t = Ui.text(a, s, 13, 0xFF999999, Gravity.START);
        t.setPadding(0, (int) (14 * a.getResources().getDisplayMetrics().density), 0, (int) (6 * a.getResources().getDisplayMetrics().density));
        return t;
    }

    /** Window to choose name, format, level, password and destination, then creates the archive. */
    static void compress(Activity a, List<File> sources, File defaultDir, Runnable after) {
        final float dp = a.getResources().getDisplayMetrics().density;
        String first = sources.get(0).getName();
        int dot = first.lastIndexOf('.');
        String suggest = sources.size() == 1 ? (sources.get(0).isFile() && dot > 0 ? first.substring(0, dot) : first)
                : (defaultDir.getName().isEmpty() || defaultDir.equals(Util.ROOT) ? "Archivo" : defaultDir.getName());
        final File[] dest = {defaultDir};
        final int[] fmt = {0}, level = {2};

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (24 * dp), (int) (22 * dp), (int) (24 * dp), (int) (8 * dp));
        TextView head = Ui.text(a, "Comprimir " + (sources.size() == 1 ? "«" + first + "»" : sources.size() + " elementos"), 20, Look.text(), Gravity.START);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setMaxLines(2);
        box.addView(head);

        box.addView(label(a, "Nombre"));
        EditText name = new EditText(a);
        name.setSingleLine(true);
        name.setText(suggest);
        name.setSelection(name.length());
        name.setTextColor(Look.text());
        name.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
        box.addView(name, new LinearLayout.LayoutParams(-1, -2));

        box.addView(label(a, "Formato"));
        EditText pass = new EditText(a);
        TextView passNote = Ui.text(a, "", 12, 0xFF999999, Gravity.START);
        Runnable lock = () -> {
            boolean can = Archives.canLock(FORMATS[fmt[0]]);
            pass.setEnabled(can);
            pass.setAlpha(can ? 1f : 0.4f);
            if (!can) pass.setText("");
            passNote.setText(can ? "Cifrado AES-256. Déjalo vacío para no proteger el archivo."
                    : Archives.label(FORMATS[fmt[0]]) + " no admite contraseña aquí; usa ZIP si la necesitas.");
        };
        box.addView(chips(a, new String[]{"ZIP", "7Z", "TAR", "TAR.GZ", "TAR.XZ"}, fmt, lock));

        box.addView(label(a, "Nivel de compresión"));
        box.addView(chips(a, LEVELS, level, () -> { }));

        box.addView(label(a, "Contraseña (opcional)"));
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pass.setSingleLine(true);
        pass.setHint("Sin contraseña");
        pass.setTextColor(Look.text());
        pass.setHintTextColor(0xFF888888);
        pass.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
        box.addView(pass, new LinearLayout.LayoutParams(-1, -2));
        box.addView(passNote);
        lock.run();

        box.addView(label(a, "Guardar en"));
        TextView where = Ui.text(a, "", 15, Look.text(), Gravity.START);
        Runnable showDest = () -> where.setText("📁  " + (dest[0].equals(Util.ROOT) ? "Almacenamiento" : dest[0].getPath().replace(Util.ROOT.getPath(), "")));
        showDest.run();
        where.setPadding((int) (14 * dp), (int) (12 * dp), (int) (14 * dp), (int) (12 * dp));
        where.setBackground(Ui.round(a, Look.card(), 14));
        where.setOnClickListener(v -> Pick.folder(a, dest[0], "Guardar aquí", f -> { dest[0] = f; showDest.run(); }));
        box.addView(where);

        LinearLayout row = new LinearLayout(a);
        TextView no = Ui.text(a, "Cancelar", 16, Look.text(), Gravity.CENTER);
        TextView yes = Ui.text(a, "Comprimir", 16, Ui.BLUE, Gravity.CENTER);
        yes.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(no, new LinearLayout.LayoutParams(0, (int) (54 * dp), 1));
        row.addView(yes, new LinearLayout.LayoutParams(0, (int) (54 * dp), 1));
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
        rl.topMargin = (int) (10 * dp);
        box.addView(row, rl);

        ScrollView scroll = new ScrollView(a);
        scroll.setBackground(Ui.round(a, Look.dialog(), 28));
        scroll.addView(box);
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(scroll);
        Window w = dialog.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        no.setOnClickListener(v -> dialog.dismiss());
        yes.setOnClickListener(v -> {
            String n = name.getText().toString().trim();
            if (n.isEmpty() || n.contains("/") || n.startsWith(".")) { Util.toast(a, "Escribe un nombre válido"); return; }
            dialog.dismiss();
            char[] pw = pass.length() == 0 || !pass.isEnabled() ? null : new char[pass.length()];
            if (pw != null) pass.getText().getChars(0, pw.length, pw, 0);
            run(a, sources, dest[0], n, FORMATS[fmt[0]], level[0], pw, after);
        });
        dialog.show();
        w.setLayout((int) (a.getResources().getDisplayMetrics().widthPixels - 32 * dp), -2);
    }

    static void run(Activity a, List<File> sources, File dest, String name, String fmt, int level, char[] pw, Runnable after) {
        final File[] made = new File[1];
        Work.run(a, "Comprimiendo…", p -> made[0] = Archives.compress(sources, dest, name, fmt, level, pw, p), err -> {
            if (err == null) {
                Util.scan(a, made[0]);
                Util.toast(a, "Creado «" + made[0].getName() + "» (" + Formatter.formatFileSize(a, made[0].length()) + ")");
            } else if (err instanceof Archives.Cancelled) Util.toast(a, "Compresión cancelada");
            else Work.say(a, "No se pudo comprimir", Work.message(err));
            if (after != null) after.run();
        });
    }

    // ---- Properties ----

    static void properties(Activity a, List<File> files) {
        AlertDialog d = new AlertDialog.Builder(a).setTitle(files.size() == 1 ? "Propiedades" : "Propiedades (" + files.size() + ")")
                .setMessage("Calculando…").setPositiveButton("Cerrar", null).show();
        new Thread(() -> {
            long[] t = new long[3]; // bytes, files, folders
            for (File f : files) count(f, t);
            StringBuilder s = new StringBuilder();
            if (files.size() == 1) {
                File f = files.get(0);
                String k = Archives.kind(f);
                s.append("Nombre: ").append(f.getName()).append("\n");
                s.append("Ubicación: ").append(f.getParent()).append("\n");
                s.append("Tipo: ").append(f.isDirectory() ? "Carpeta" : k != null ? "Archivo comprimido " + Archives.label(k) : mime(f)).append("\n");
                s.append("Modificado: ").append(DateFormat.format("d MMM yyyy, HH:mm", f.lastModified())).append("\n");
            }
            s.append("Tamaño: ").append(Formatter.formatFileSize(a, t[0])).append(" (").append(t[0]).append(" bytes)\n");
            if (t[2] > 0 || files.size() > 1) s.append("Contenido: ").append(t[1]).append(" archivos, ").append(t[2]).append(" carpetas");
            final String text = s.toString().trim();
            a.runOnUiThread(() -> { if (!a.isDestroyed()) d.setMessage(text); });
        }).start();
    }

    private static String mime(File f) {
        String m = ArchiveProvider.mime(f);
        return m == null || m.equals("application/octet-stream") ? "Archivo" : m;
    }

    private static void count(File f, long[] t) {
        if (f.isDirectory()) {
            File[] all = f.listFiles();
            if (all != null) for (File c : all) count(c, t);
            t[2]++;
        } else {
            t[0] += f.length();
            t[1]++;
        }
    }
}
