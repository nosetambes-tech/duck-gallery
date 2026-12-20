package com.duck.gallery;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.*;

/** Dictionary and translation of a word. Needs Internet and only runs when the reader asks for it; the books never need it. */
final class Lookup {
    private Lookup() { }

    interface Result { void done(String text, String error); }

    static final String[][] LANGS = {{"es", "Español"}, {"en", "Inglés"}, {"fr", "Francés"}, {"pt", "Portugués"}, {"it", "Italiano"}, {"de", "Alemán"}};

    private static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", "Archivitos/1.0 (lector)");
        c.setRequestProperty("Accept", "application/json");
        if (c.getResponseCode() >= 400) throw new FileNotFoundException(String.valueOf(c.getResponseCode()));
        try (InputStream in = c.getInputStream()) { return new String(BookEngine.readAll(in, 2 << 20), "UTF-8"); }
    }

    static void define(String word, String lang, Result r) {
        new Thread(() -> {
            String w = word.trim().replaceAll("^[\\p{Punct}¿¡«»“”‘’]+|[\\p{Punct}¿¡«»“”‘’]+$", "");
            if (w.isEmpty() || w.contains(" ") && w.length() > 40) { r.done(null, "Selecciona una sola palabra"); return; }
            String[] tries = {w, w.toLowerCase(Locale.ROOT)};
            IOException last = null;
            for (String t : tries) {
                try {
                    String json = get("https://" + lang + ".wiktionary.org/api/rest_v1/page/definition/" + URLEncoder.encode(t, "UTF-8").replace("+", "%20"));
                    String s = parse(new JSONObject(json), lang);
                    if (!s.isEmpty()) { r.done(s, null); return; }
                } catch (FileNotFoundException e) { last = e; }
                catch (IOException e) { r.done(null, "Sin conexión o el servicio no responde"); return; }
                catch (org.json.JSONException e) { last = new IOException(e); }
            }
            r.done(null, "No se encontró «" + w + "» en el diccionario");
        }).start();
    }

    private static String parse(JSONObject o, String lang) {
        StringBuilder sb = new StringBuilder();
        List<String> keys = new ArrayList<>();
        if (o.has(lang)) keys.add(lang);
        for (Iterator<String> it = o.keys(); it.hasNext(); ) { String k = it.next(); if (!keys.contains(k)) keys.add(k); }
        for (String k : keys) {
            JSONArray a = o.optJSONArray(k);
            if (a == null) continue;
            int shown = 0;
            for (int i = 0; i < a.length() && shown < 4; i++) {
                JSONObject e = a.optJSONObject(i);
                if (e == null) continue;
                JSONArray defs = e.optJSONArray("definitions");
                if (defs == null) continue;
                StringBuilder part = new StringBuilder();
                for (int j = 0; j < defs.length() && j < 5; j++) {
                    JSONObject d = defs.optJSONObject(j);
                    String t = d == null ? "" : BookEngine.clean(d.optString("definition"));
                    if (!t.isEmpty()) part.append(j + 1).append(". ").append(t).append("\n");
                }
                if (part.length() == 0) continue;
                sb.append(e.optString("partOfSpeech", "")).append("\n").append(part).append("\n");
                shown++;
            }
            if (sb.length() > 0) break; // the language of the dictionary first; others only if it has nothing
        }
        return sb.toString().trim();
    }

    static void translate(String text, String target, Result r) {
        new Thread(() -> {
            try {
                String q = text.trim();
                if (q.length() > 450) q = q.substring(0, 450);
                String json = get("https://api.mymemory.translated.net/get?q=" + URLEncoder.encode(q, "UTF-8") + "&langpair=Autodetect%7C" + target);
                String t = new JSONObject(json).getJSONObject("responseData").optString("translatedText");
                if (t.isEmpty()) r.done(null, "No hubo traducción");
                else r.done(BookEngine.unescape(t), null);
            } catch (IOException e) { r.done(null, "Sin conexión o el servicio no responde"); }
            catch (org.json.JSONException e) { r.done(null, "Respuesta no válida del traductor"); }
        }).start();
    }
}
