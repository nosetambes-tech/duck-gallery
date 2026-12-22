package com.duck.gallery;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONObject;

/** Copy of everything the person saved in the Bible (marks, notes, history, plans, daily verses, settings) as one JSON file. */
final class BibleBackup {
    private BibleBackup() { }

    private static final String[] INTS = {"size", "font", "spacing", "mode", "brightness", "version", "tts_pitch", "tts_rate"};
    private static final String[] BOOLS = {"keepOn", "hideAudio"};

    static String export(Context c) throws Exception {
        SQLiteDatabase db = BibleData.get(c).raw();
        JSONObject root = new JSONObject();
        root.put("app", "Archivitos Biblia");
        root.put("format", 1);
        JSONArray marks = new JSONArray();
        try (Cursor k = db.rawQuery("SELECT book, chapter, verse, bookmark, hl, note, bm_ts, hl_ts, note_ts FROM marks", null)) {
            while (k.moveToNext()) {
                JSONArray m = new JSONArray();
                for (int i = 0; i < 9; i++) { if (i == 5) m.put(k.getString(i)); else m.put(k.getLong(i)); }
                marks.put(m);
            }
        }
        root.put("marks", marks);
        JSONArray searches = new JSONArray();
        try (Cursor k = db.rawQuery("SELECT q, ts FROM searches", null)) { while (k.moveToNext()) searches.put(new JSONArray().put(k.getString(0)).put(k.getLong(1))); }
        root.put("searches", searches);
        JSONArray recent = new JSONArray();
        try (Cursor k = db.rawQuery("SELECT book, chapter, ts FROM recent", null)) { while (k.moveToNext()) recent.put(new JSONArray().put(k.getInt(0)).put(k.getInt(1)).put(k.getLong(2))); }
        root.put("recent", recent);
        JSONArray plans = new JSONArray();
        try (Cursor k = db.rawQuery("SELECT plan, mode, start_day, notify, time FROM plan_state", null)) {
            while (k.moveToNext()) plans.put(new JSONArray().put(k.getInt(0)).put(k.getInt(1)).put(k.getLong(2)).put(k.getInt(3)).put(k.getInt(4)));
        }
        root.put("plans", plans);
        JSONArray views = new JSONArray();
        try (Cursor k = db.rawQuery("SELECT plan, mode, day, book, chapter FROM plan_view", null)) {
            while (k.moveToNext()) views.put(new JSONArray().put(k.getInt(0)).put(k.getInt(1)).put(k.getInt(2)).put(k.getInt(3)).put(k.getInt(4)));
        }
        root.put("planViews", views);
        JSONArray dl = new JSONArray();
        for (BibleData.Daily d : BibleData.get(c).dailies()) {
            JSONObject o = new JSONObject();
            o.put("title", d.title);
            JSONArray bs = new JSONArray();
            for (int b : d.books) bs.put(b);
            o.put("books", bs).put("verse", d.verse).put("day", d.day).put("notify", d.notify).put("time", d.time);
            dl.put(o);
        }
        root.put("dailies", dl);
        SharedPreferences p = BibleUi.prefs(c);
        JSONObject st = new JSONObject();
        for (String s : INTS) if (p.contains(s)) st.put(s, p.getInt(s, 0));
        for (String s : BOOLS) if (p.contains(s)) st.put(s, p.getBoolean(s, false));
        if (p.contains("tts_lang")) st.put("tts_lang", p.getString("tts_lang", ""));
        root.put("settings", st);
        return root.toString(1);
    }

    /** Returns a short summary of what was loaded. wipe: erase the current data first; settings: also load the settings. */
    static String restore(Context c, String json, boolean wipe, boolean settings) throws Exception {
        JSONObject root = new JSONObject(json);
        if (!"Archivitos Biblia".equals(root.optString("app"))) throw new Exception("No es una copia de la Biblia de Archivitos");
        BibleData data = BibleData.get(c);
        if (wipe) data.wipe(true, true, true, true);
        SQLiteDatabase db = data.raw();
        db.beginTransaction();
        try {
            JSONArray marks = root.optJSONArray("marks");
            int n = marks == null ? 0 : marks.length();
            for (int i = 0; i < n; i++) {
                JSONArray m = marks.getJSONArray(i);
                ContentValues v = new ContentValues();
                v.put("book", m.getInt(0)); v.put("chapter", m.getInt(1)); v.put("verse", m.getInt(2));
                v.put("bookmark", m.getInt(3)); v.put("hl", m.getInt(4)); v.put("note", m.getString(5));
                v.put("bm_ts", m.getLong(6)); v.put("hl_ts", m.getLong(7)); v.put("note_ts", m.getLong(8));
                db.insertWithOnConflict("marks", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            }
            JSONArray a = root.optJSONArray("searches");
            for (int i = 0; a != null && i < a.length(); i++)
                db.execSQL("INSERT OR REPLACE INTO searches (q, ts) VALUES (?,?)", new Object[]{a.getJSONArray(i).getString(0), a.getJSONArray(i).getLong(1)});
            a = root.optJSONArray("recent");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONArray r = a.getJSONArray(i);
                db.execSQL("INSERT OR REPLACE INTO recent (book, chapter, ts) VALUES (?,?,?)", new Object[]{r.getInt(0), r.getInt(1), r.getLong(2)});
            }
            a = root.optJSONArray("plans");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONArray r = a.getJSONArray(i);
                db.execSQL("INSERT OR REPLACE INTO plan_state (plan, mode, start_day, notify, time) VALUES (?,?,?,?,?)", new Object[]{r.getInt(0), r.getInt(1), r.getLong(2), r.getInt(3), r.getInt(4)});
            }
            a = root.optJSONArray("planViews");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONArray r = a.getJSONArray(i);
                db.execSQL("INSERT OR IGNORE INTO plan_view (plan, mode, day, book, chapter) VALUES (?,?,?,?,?)", new Object[]{r.getInt(0), r.getInt(1), r.getInt(2), r.getInt(3), r.getInt(4)});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        JSONArray dl = root.optJSONArray("dailies");
        if (dl != null && dl.length() > 0) {
            data.wipe(false, false, true, false);
            for (int i = 0; i < dl.length(); i++) {
                JSONObject o = dl.getJSONObject(i);
                BibleData.Daily d = new BibleData.Daily();
                d.title = o.getString("title");
                JSONArray bs = o.getJSONArray("books");
                for (int j = 0; j < bs.length(); j++) d.books.add(bs.getInt(j));
                d.verse = o.optString("verse", "");
                d.day = o.optLong("day", 0);
                d.notify = o.optBoolean("notify", false);
                d.time = o.optInt("time", 480);
                data.saveDaily(d);
            }
        }
        if (settings) {
            JSONObject st = root.optJSONObject("settings");
            if (st != null) {
                SharedPreferences.Editor e = BibleUi.prefs(c).edit();
                for (String s : INTS) if (st.has(s)) e.putInt(s, st.getInt(s));
                for (String s : BOOLS) if (st.has(s)) e.putBoolean(s, st.getBoolean(s));
                if (st.has("tts_lang")) e.putString("tts_lang", st.getString("tts_lang"));
                e.apply();
            }
        }
        BibleAlarm.rescheduleAll(c);
        return "Se cargaron " + (root.optJSONArray("marks") == null ? 0 : root.getJSONArray("marks").length()) + " marcas y notas";
    }
}
