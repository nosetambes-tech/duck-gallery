package com.duck.gallery;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.text.DateFormat;
import java.util.*;

/** Everything a photo or video carries: file data, image data and every metadata block (EXIF, GPS, XMP, IPTC, ICC, …). */
public class InfoActivity extends Activity {
    private File file;
    private LinearLayout body;
    private TextView hashView;
    private final StringBuilder plain = new StringBuilder();
    private volatile boolean dead;

    static void start(Activity a, File f) {
        a.startActivity(new Intent(a, InfoActivity.class).putExtra("path", f.getPath()));
    }

    private int dp(float v) { return Ui.dp(this, v); }
    private int grey() { return Look.light ? 0xFF666666 : 0xFF9A9A9A; }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        String p = getIntent().getStringExtra("path");
        if (p == null) { finish(); return; }
        file = new File(p);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(Look.background());
        setContentView(root);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(4), dp(8), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, this::finish), dp(48), dp(48));
        TextView t = Ui.text(this, "Información", 20, Look.text(), Gravity.START);
        t.setTypeface(Look.bold());
        t.setPadding(dp(6), 0, 0, 0);
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(Ui.icon(this, R.drawable.ic_copy, () -> {
            ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Información", plain.toString()));
            Util.toast(this, "Copiado");
        }), dp(48), dp(48));
        top.addView(Ui.icon(this, R.drawable.ic_send, () -> startActivity(Intent.createChooser(
                new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, plain.toString()), "Compartir información"))), dp(48), dp(48));
        root.addView(top, -1, dp(52));

        ScrollView sv = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(6), dp(14), dp(24));
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));

        TextView wait = Ui.text(this, "Leyendo…", 15, grey(), Gravity.CENTER);
        wait.setPadding(0, dp(40), 0, 0);
        body.addView(wait);

        new Thread(() -> {
            final List<Object[]> base = basics();
            MetaScan.Result scan = null;
            String err = null;
            try { scan = MetaScan.scan(file); } catch (Throwable e) { err = e.getMessage() == null ? e.toString() : e.getMessage(); }
            final MetaScan.Result r = scan;
            final String fail = err;
            runOnUiThread(() -> { if (!dead) render(base, r, fail); });
            hash();
        }, "info").start();
    }

    @Override protected void onDestroy() { super.onDestroy(); dead = true; }

    // ------------------------------------------------------------------ data

    private static String date(long t) {
        return t <= 0 ? null : DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.MEDIUM, new Locale("es")).format(new Date(t));
    }

    private static String size(long n) {
        return String.valueOf(n);
    }

    /** File and picture facts that do not depend on the metadata blocks: {section, key, value}. */
    private List<Object[]> basics() {
        List<Object[]> l = new ArrayList<>();
        String F = "Archivo", I = "Imagen";
        l.add(new Object[]{F, "Nombre", file.getName()});
        l.add(new Object[]{F, "Carpeta", String.valueOf(file.getParent())});
        l.add(new Object[]{F, "Tamaño", Formatter.formatFileSize(this, file.length()) + "  (" + String.format(Locale.US, "%,d", file.length()) + " bytes)"});
        l.add(new Object[]{F, "Modificado", date(file.lastModified())});
        String mime = ArchiveProvider.mime(file);
        if (mime != null) l.add(new Object[]{F, "Tipo (MIME)", mime});
        l.add(new Object[]{F, "Favorita", Store.isFavorite(file) ? "Sí" : "No"});
        l.add(new Object[]{F, "Permisos", (file.canRead() ? "lectura " : "") + (file.canWrite() ? "escritura" : "solo lectura")});
        if (Util.isVideo(file)) {
            MediaMetadataRetriever m = new MediaMetadataRetriever();
            try {
                m.setDataSource(file.getPath());
                String w = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                String h = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                if (w != null && h != null) l.add(new Object[]{"Video", "Resolución", w + " × " + h + " px"});
                String d = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (d != null) { long s = Long.parseLong(d) / 1000; l.add(new Object[]{"Video", "Duración", String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)}); }
                String br = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE);
                if (br != null) l.add(new Object[]{"Video", "Tasa de bits", String.format(Locale.US, "%.2f Mb/s", Long.parseLong(br) / 1e6)});
                String fps = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE);
                if (fps != null) l.add(new Object[]{"Video", "Fotogramas por segundo", fps});
                String rot = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                if (rot != null) l.add(new Object[]{"Video", "Rotación", rot + "°"});
                String mt = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE);
                if (mt != null) l.add(new Object[]{"Video", "Códec / contenedor", mt});
                String dt = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE);
                if (dt != null) l.add(new Object[]{"Video", "Fecha de grabación", dt});
                String loc = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION);
                if (loc != null) l.add(new Object[]{"Video", "Ubicación (ISO 6709)", loc});
            } catch (Throwable ignored) {
            } finally { try { m.release(); } catch (Throwable ignored) { } }
        } else {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), o);
            if (o.outWidth > 0) {
                l.add(new Object[]{I, "Dimensiones", o.outWidth + " × " + o.outHeight + " px"});
                l.add(new Object[]{I, "Megapíxeles", String.format(Locale.US, "%.2f MP", o.outWidth * (double) o.outHeight / 1e6)});
                int g = gcd(o.outWidth, o.outHeight);
                l.add(new Object[]{I, "Proporción", (o.outWidth / g) + ":" + (o.outHeight / g) + (o.outWidth > o.outHeight ? "  (horizontal)" : o.outWidth < o.outHeight ? "  (vertical)" : "  (cuadrada)")});
                if (o.outMimeType != null) l.add(new Object[]{I, "Formato detectado", o.outMimeType});
                if (o.outColorSpace != null) l.add(new Object[]{I, "Espacio de color", String.valueOf(o.outColorSpace.getName())});
                if (o.outConfig != null) l.add(new Object[]{I, "Configuración de píxel", String.valueOf(o.outConfig)});
                l.add(new Object[]{I, "Peso por píxel", String.format(Locale.US, "%.2f bytes", file.length() / (double) (o.outWidth * (long) o.outHeight))});
            }
        }
        return l;
    }

    private static int gcd(int a, int b) { return b == 0 ? Math.max(1, a) : gcd(b, a % b); }

    private void hash() {
        try (InputStream in = new FileInputStream(file)) {
            MessageDigest sha = MessageDigest.getInstance("SHA-256"), md5 = MessageDigest.getInstance("MD5");
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) { sha.update(buf, 0, n); md5.update(buf, 0, n); }
            final String s = hex(sha.digest()), m = hex(md5.digest());
            runOnUiThread(() -> {
                if (dead || hashView == null) return;
                hashView.setText("MD5  " + m + "\nSHA-256  " + s);
                plain.append("\nHuellas\n  MD5: ").append(m).append("\n  SHA-256: ").append(s).append('\n');
            });
        } catch (Throwable e) {
            runOnUiThread(() -> { if (!dead && hashView != null) hashView.setText("No se pudo calcular"); });
        }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    // ------------------------------------------------------------------ screen

    private void render(List<Object[]> base, MetaScan.Result r, String fail) {
        body.removeAllViews();
        plain.setLength(0);
        plain.append(file.getName()).append('\n');

        // preview
        ImageView pic = new ImageView(this);
        pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
        pic.setBackground(Ui.round(this, Look.card(), 22));
        pic.setClipToOutline(true);
        body.addView(pic, new LinearLayout.LayoutParams(-1, dp(190)));
        Thumbs.load(pic, file, file.lastModified(), 600);

        // summary line
        if (r != null) {
            TextView sum = Ui.text(this, r.format + (r.width > 0 ? "  ·  " + r.width + " × " + r.height : "") + "  ·  " + Formatter.formatFileSize(this, file.length()), 14, grey(), Gravity.CENTER);
            sum.setPadding(0, dp(10), 0, dp(4));
            body.addView(sum);
            if (r.hasGps()) body.addView(mapButton(r));
            int id = r.identifiable();
            if (id > 0) {
                TextView w = Ui.text(this, "⚠  " + id + " datos pueden identificarte (ubicación, cámara, autor…)", 13, 0xFFE0834B, Gravity.CENTER);
                w.setPadding(dp(8), dp(4), dp(8), dp(4));
                body.addView(w);
            }
        }

        if (r != null) body.addView(originCard(r));

        // base sections, in order of appearance
        LinkedHashMap<String, List<String[]>> sec = new LinkedHashMap<>();
        for (Object[] o : base) {
            if (o[2] == null) continue;
            sec.computeIfAbsent((String) o[0], k -> new ArrayList<>()).add(new String[]{(String) o[1], (String) o[2], "0"});
        }
        for (Map.Entry<String, List<String[]>> e : sec.entrySet()) body.addView(card(e.getKey(), e.getValue(), false));

        // hashes
        LinearLayout hc = cardShell("Huellas digitales");
        hashView = Ui.text(this, "Calculando…", 13, Look.text(), Gravity.START);
        hashView.setTextIsSelectable(true);
        hashView.setTypeface(android.graphics.Typeface.MONOSPACE);
        hc.addView(hashView);
        body.addView(hc);

        if (fail != null) {
            body.addView(note("No se pudo leer los metadatos: " + fail));
        } else if (r != null) {
            if (r.items.isEmpty()) body.addView(note("Este archivo no trae metadatos adicionales."));
            for (String cat : MetaScan.ORDER) {
                List<String[]> rows = new ArrayList<>();
                for (MetaScan.Item it : r.items) if (it.cat.equals(cat)) rows.add(new String[]{it.key, it.value, String.valueOf(it.risk)});
                if (!rows.isEmpty()) body.addView(card(cat, rows, true));
            }
            // categories not in ORDER, if any
            Set<String> known = new HashSet<>(Arrays.asList(MetaScan.ORDER));
            LinkedHashMap<String, List<String[]>> other = new LinkedHashMap<>();
            for (MetaScan.Item it : r.items) if (!known.contains(it.cat)) other.computeIfAbsent(it.cat, k -> new ArrayList<>()).add(new String[]{it.key, it.value, String.valueOf(it.risk)});
            for (Map.Entry<String, List<String[]>> e : other.entrySet()) body.addView(card(e.getKey(), e.getValue(), true));
            for (String n : r.notes) body.addView(note(n));
        }
        TextView hint = Ui.text(this, "Mantén pulsado un valor para copiarlo. Para borrar o editar estos datos usa «Analizar metadatos».", 12, grey(), Gravity.CENTER);
        hint.setPadding(dp(8), dp(18), dp(8), 0);
        body.addView(hint);
    }

    /** First value whose key (ignoring a prefix such as "EXIF · " or "tiff:") matches one of the names, in priority order. */
    private static String pick(MetaScan.Result r, String... names) {
        for (String n : names) {
            for (MetaScan.Item it : r.items) {
                String k = it.key;
                int cut = Math.max(k.lastIndexOf(':'), Math.max(k.lastIndexOf('·'), k.lastIndexOf(' ')));
                String tail = cut >= 0 ? k.substring(cut + 1).trim() : k;
                if (tail.equalsIgnoreCase(n) || k.equalsIgnoreCase(n)) return it.value;
            }
        }
        return null;
    }

    private static String or(String v) { return v == null || v.isEmpty() ? "No trae" : v; }

    /** Plain-language answer to "where, with what and when was this taken?". */
    private View originCard(MetaScan.Result r) {
        List<String[]> rows = new ArrayList<>();
        String make = pick(r, "Make", "Manufacturer"), model = pick(r, "Model");
        String device = make == null ? model : model == null ? make : (model.toLowerCase(Locale.ROOT).startsWith(make.toLowerCase(Locale.ROOT)) ? model : make + " " + model);
        rows.add(new String[]{"Dispositivo con el que se tomó", or(device), "0"});
        String lens = pick(r, "LensModel", "LensMake");
        if (lens != null) rows.add(new String[]{"Lente", lens, "0"});
        String when = pick(r, "DateTimeOriginal", "DateTimeDigitized", "CreateDate", "DateTime", "Fecha de creación (mvhd)");
        String off = pick(r, "OffsetTimeOriginal", "OffsetTime");
        rows.add(new String[]{"Fecha y hora de captura", when == null ? "No trae (solo la fecha de modificación del archivo)" : when + (off != null ? "  (zona " + off + ")" : ""), "0"});
        String soft = pick(r, "Software", "ProcessingSoftware", "CreatorTool");
        if (soft != null) rows.add(new String[]{"Software / app", soft, "0"});
        StringBuilder cam = new StringBuilder();
        String[][] parts = {{"Exposición", "ExposureTime"}, {"Apertura", "FNumber"}, {"ISO", "ISO"}, {"Focal", "FocalLength"}, {"Flash", "Flash"}};
        for (String[] pa : parts) { String v = pick(r, pa[1]); if (v != null) cam.append(cam.length() > 0 ? "  ·  " : "").append(pa[0]).append(' ').append(v); }
        if (cam.length() > 0) rows.add(new String[]{"Ajustes de la cámara", cam.toString(), "0"});
        String dir = pick(r, "GPSImgDirection");
        if (r.hasGps()) {
            rows.add(new String[]{"Ubicación (latitud, longitud)", String.format(Locale.US, "%.6f, %.6f", r.lat, r.lon), "2"});
            String alt = pick(r, "GPSAltitude");
            if (alt != null) rows.add(new String[]{"Altitud", alt, "2"});
            if (dir != null) rows.add(new String[]{"Dirección hacia la que apuntaba", dir, "2"});
            String area = pick(r, "GPSAreaInformation", "GPSProcessingMethod");
            if (area != null) rows.add(new String[]{"Lugar / método GPS", area, "2"});
        } else rows.add(new String[]{"Ubicación", "No trae (sin GPS en el archivo)", "0"});
        rows.add(new String[]{"Origen probable", guessSource(r, device != null), "0"});
        LinearLayout c = (LinearLayout) card("¿Dónde, con qué y cuándo se tomó?", rows, false);
        if (r.hasGps()) {
            final TextView place = Ui.press(Ui.text(this, "Ver el nombre del lugar", 14, Ui.BLUE, Gravity.START));
            place.setPadding(0, dp(12), 0, dp(4));
            place.setOnClickListener(v -> resolvePlace(r, place));
            c.addView(place);
        }
        return c;
    }

    private String guessSource(MetaScan.Result r, boolean hasCamera) {
        String n = file.getName().toLowerCase(Locale.ROOT), dir = String.valueOf(file.getParent()).toLowerCase(Locale.ROOT);
        String by = null;
        if (n.startsWith("screenshot") || dir.contains("screenshot") || n.contains("captura")) by = "una captura de pantalla";
        else if (n.contains("-wa") || dir.contains("whatsapp")) by = "WhatsApp (recibida o enviada por ese chat)";
        else if (n.startsWith("fb_img") || dir.contains("facebook")) by = "Facebook";
        else if (dir.contains("telegram")) by = "Telegram";
        else if (dir.contains("instagram")) by = "Instagram";
        else if (dir.contains("download")) by = "una descarga";
        else if (n.matches("[0-9a-f]{24,}\\..*")) by = "una descarga de internet (nombre generado por una web o app)";
        String soft = pick(r, "Software", "CreatorTool", "ProcessingSoftware");
        if (hasCamera && by == null) return "Tomada con la cámara del dispositivo indicado" + (soft != null ? " (luego pasó por: " + soft + ")" : "");
        if (hasCamera) return "Hecha con una cámara, pero la carpeta o el nombre indican que vino de " + by;
        if (by != null) return "Parece venir de " + by + "; no trae datos de cámara";
        return "No trae datos de cámara: puede ser una captura, una descarga, un dibujo o una foto a la que le quitaron los metadatos";
    }

    /** Asks the phone's geocoder for the place name (it may use the internet, so only when tapped). */
    private void resolvePlace(MetaScan.Result r, TextView out) {
        out.setText("Buscando…");
        new Thread(() -> {
            String text;
            try {
                if (!android.location.Geocoder.isPresent()) throw new Exception("sin servicio");
                List<android.location.Address> l = new android.location.Geocoder(this, new Locale("es")).getFromLocation(r.lat, r.lon, 1);
                if (l == null || l.isEmpty()) throw new Exception("sin resultados");
                android.location.Address a = l.get(0);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i <= a.getMaxAddressLineIndex(); i++) sb.append(i > 0 ? ", " : "").append(a.getAddressLine(i));
                text = "Lugar: " + sb;
            } catch (Throwable e) {
                text = "No se pudo obtener el nombre (hace falta internet y el servicio de mapas del teléfono)";
            }
            final String t2 = text;
            runOnUiThread(() -> { if (!dead) { out.setTextColor(Look.text()); out.setTextIsSelectable(true); out.setText(t2); } });
        }).start();
    }

    private View note(String s) {
        TextView n = Ui.text(this, s, 13, grey(), Gravity.START);
        n.setPadding(dp(6), dp(10), dp(6), 0);
        return n;
    }

    private View mapButton(MetaScan.Result r) {
        String label = String.format(Locale.US, "Ver en el mapa  (%.5f, %.5f)", r.lat, r.lon);
        TextView b = Ui.press(Ui.text(this, label, 14, 0xFFFFFFFF, Gravity.CENTER));
        b.setBackground(Ui.round(this, 0xFF3B82F6, 22));
        b.setPadding(dp(18), dp(10), dp(18), dp(10));
        b.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(String.format(Locale.US, "geo:%f,%f?q=%f,%f", r.lat, r.lon, r.lat, r.lon))));
            } catch (Exception e) { Util.toast(this, "No hay una app de mapas"); }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout cardShell(String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.round(this, Look.card(), 20));
        c.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView h = Ui.text(this, title, 15, Ui.BLUE, Gravity.START);
        h.setTypeface(Look.bold());
        h.setPadding(0, 0, 0, dp(6));
        c.addView(h);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(12);
        c.setLayoutParams(lp);
        plain.append('\n').append(title).append('\n');
        return c;
    }

    private View card(String title, List<String[]> rows, boolean meta) {
        LinearLayout c = cardShell(title + (meta ? "  ·  " + rows.size() : ""));
        for (String[] row : rows) {
            boolean risk = !row[2].equals("0");
            TextView k = Ui.text(this, (risk ? "⚠ " : "") + row[0], 12, risk ? 0xFFE0834B : grey(), Gravity.START);
            k.setPadding(0, dp(8), 0, 0);
            String v = row[1].length() > 4000 ? row[1].substring(0, 4000) + "… (recortado)" : row[1];
            TextView val = Ui.text(this, v, 15, Look.text(), Gravity.START);
            val.setTextIsSelectable(true);
            c.addView(k);
            c.addView(val);
            plain.append("  ").append(row[0]).append(": ").append(row[1]).append('\n');
        }
        return c;
    }
}
