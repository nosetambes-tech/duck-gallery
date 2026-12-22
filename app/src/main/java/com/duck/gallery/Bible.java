package com.duck.gallery;

import android.content.Context;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The Bible text, read from the files inside the app (works without internet). */
final class Bible {
    static final String[] NAMES = {"Génesis", "Éxodo", "Levítico", "Números", "Deuteronomio", "Josué", "Jueces", "Rut", "1 Samuel", "2 Samuel",
            "1 Reyes", "2 Reyes", "1 Crónicas", "2 Crónicas", "Esdras", "Nehemías", "Ester", "Job", "Salmos", "Proverbios", "Eclesiastés",
            "Cantares", "Isaías", "Jeremías", "Lamentaciones", "Ezequiel", "Daniel", "Oseas", "Joel", "Amós", "Abdías", "Jonás", "Miqueas",
            "Nahúm", "Habacuc", "Sofonías", "Hageo", "Zacarías", "Malaquías", "Mateo", "Marcos", "Lucas", "Juan", "Hechos", "Romanos",
            "1 Corintios", "2 Corintios", "Gálatas", "Efesios", "Filipenses", "Colosenses", "1 Tesalonicenses", "2 Tesalonicenses",
            "1 Timoteo", "2 Timoteo", "Tito", "Filemón", "Hebreos", "Santiago", "1 Pedro", "2 Pedro", "1 Juan", "2 Juan", "3 Juan", "Judas", "Apocalipsis"};

    static final String[] FILES = {"oso", "rv1865", "rv1909"};
    static final String[] TITLES = {"Biblia del Oso (1569)", "Reina-Valera 1865", "Reina-Valera 1909"};

    private static Bible cache;
    private static String cachedFile;

    /** text[book][chapter - 1][verse - 1]; a verse the version does not have is "". */
    final String[][][] text;
    final String file;

    private Bible(String file, String[][][] text) { this.file = file; this.text = text; }

    static synchronized Bible load(Context c, String file) throws IOException {
        if (cache != null && file.equals(cachedFile)) return cache;
        List<List<List<String>>> books = new ArrayList<>();
        for (int i = 0; i < NAMES.length; i++) books.add(new ArrayList<>());
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("bible/" + file + ".txt"), StandardCharsets.UTF_8), 1 << 16)) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t", 4);
                if (p.length < 4) continue;
                int b = Integer.parseInt(p[0]), ch = Integer.parseInt(p[1]), v = Integer.parseInt(p[2]);
                List<List<String>> chapters = books.get(b);
                while (chapters.size() < ch) chapters.add(new ArrayList<>());
                List<String> verses = chapters.get(ch - 1);
                while (verses.size() < v) verses.add("");
                verses.set(v - 1, p[3]);
            }
        }
        String[][][] t = new String[books.size()][][];
        for (int b = 0; b < t.length; b++) {
            t[b] = new String[books.get(b).size()][];
            for (int c2 = 0; c2 < t[b].length; c2++) t[b][c2] = books.get(b).get(c2).toArray(new String[0]);
        }
        cache = new Bible(file, t);
        cachedFile = file;
        return cache;
    }

    int chapters(int book) { return text[book].length; }

    static String plain(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
    }

    /** One search hit. */
    static final class Hit { int book, chapter, verse; String text; }

    private String[][][] norm;

    private synchronized void prepare() {
        if (norm != null) return;
        String[][][] n = new String[text.length][][];
        for (int b = 0; b < text.length; b++) {
            n[b] = new String[text[b].length][];
            for (int c = 0; c < text[b].length; c++) {
                n[b][c] = new String[text[b][c].length];
                for (int v = 0; v < text[b][c].length; v++) n[b][c][v] = plain(text[b][c][v]);
            }
        }
        norm = n;
    }

    /**
     * scope: 0 everything, 1 Old Testament, 2 New Testament, 3 only {@code book}.
     * exact: the whole phrase in order; otherwise every word must appear. Accents and capitals do not matter.
     */
    List<Hit> search(String query, int scope, boolean exact, int book, int limit) {
        List<Hit> out = new ArrayList<>();
        String q = plain(query).trim().replaceAll("\\s+", " ");
        if (q.isEmpty()) return out;
        String[] words = q.split(" ");
        prepare();
        int from = 0, to = text.length;
        if (scope == 1) to = 39; else if (scope == 2) from = 39; else if (scope == 3) { from = book; to = book + 1; }
        for (int b = from; b < to; b++)
            for (int c = 0; c < text[b].length; c++)
                for (int v = 0; v < text[b][c].length; v++) {
                    String n = norm[b][c][v];
                    if (n.isEmpty()) continue;
                    boolean ok = true;
                    if (exact) ok = n.contains(q);
                    else for (String w : words) if (!n.contains(w)) { ok = false; break; }
                    if (!ok) continue;
                    Hit h = new Hit();
                    h.book = b;
                    h.chapter = c + 1;
                    h.verse = v + 1;
                    h.text = text[b][c][v];
                    out.add(h);
                    if (out.size() >= limit) return out;
                }
        return out;
    }

    List<Hit> search(String query, int limit) { return search(query, 0, false, 0, limit); }

    /** "juan 3:16", "1 cor 13", "salmos 23 4"… → {book, chapter, verse (0 when none)} or null. */
    int[] reference(String q) {
        String s = plain(q).trim().replace('.', ' ').replace(',', ' ').replace(':', ' ').replaceAll("\\s+", " ");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^([1-3]? ?[a-z]+) (\\d+)(?: (\\d+))?$").matcher(s);
        if (!m.matches()) return null;
        String name = m.group(1).replace(" ", "");
        if (name.length() < 2) return null;
        int found = -1;
        for (int b = 0; b < NAMES.length && found < 0; b++) if (plain(NAMES[b]).replace(" ", "").equals(name)) found = b;
        for (int b = 0; b < NAMES.length && found < 0; b++) if (plain(NAMES[b]).replace(" ", "").startsWith(name)) found = b;
        if (found < 0) return null;
        int ch = Integer.parseInt(m.group(2));
        if (ch < 1 || ch > chapters(found)) return null;
        int v = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
        return new int[]{found, ch, v};
    }
}
