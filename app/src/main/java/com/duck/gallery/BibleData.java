package com.duck.gallery;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Everything the person saves in the Bible: marks, notes, searches, history, plans and daily verses. */
final class BibleData extends SQLiteOpenHelper {
    private static BibleData inst;

    static synchronized BibleData get(Context c) {
        if (inst == null) inst = new BibleData(c.getApplicationContext());
        return inst;
    }

    private BibleData(Context c) { super(c, "bible_user.db", null, 1); }

    /** A verse with something saved on it. hl: 0 none, 1-8 colors, 9 underline. */
    static final class Mark {
        int book, chapter, verse, hl;
        boolean bookmark;
        String note = "";
        long bookmarkTs, hlTs, noteTs;
    }

    /** A collection of daily verses (picked from a set of books). */
    static final class Daily {
        long id;
        String title = "";
        List<Integer> books = new ArrayList<>();
        String verse = "";       // "book:chapter:verse"
        long day;                // day the verse was picked
        boolean notify;
        int time = 8 * 60;       // minutes after midnight
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE marks (book INTEGER, chapter INTEGER, verse INTEGER, bookmark INTEGER DEFAULT 0, hl INTEGER DEFAULT 0, note TEXT DEFAULT '', "
                + "bm_ts INTEGER DEFAULT 0, hl_ts INTEGER DEFAULT 0, note_ts INTEGER DEFAULT 0, PRIMARY KEY (book, chapter, verse))");
        db.execSQL("CREATE TABLE searches (q TEXT PRIMARY KEY, ts INTEGER)");
        db.execSQL("CREATE TABLE recent (book INTEGER, chapter INTEGER, ts INTEGER, PRIMARY KEY (book, chapter))");
        db.execSQL("CREATE TABLE plan_state (plan INTEGER PRIMARY KEY, mode INTEGER, start_day INTEGER, notify INTEGER DEFAULT 0, time INTEGER DEFAULT 480)");
        db.execSQL("CREATE TABLE plan_view (plan INTEGER, mode INTEGER, day INTEGER, book INTEGER, chapter INTEGER, PRIMARY KEY (plan, mode, day, book, chapter))");
        db.execSQL("CREATE TABLE daily (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, books TEXT, verse TEXT DEFAULT '', day INTEGER DEFAULT 0, notify INTEGER DEFAULT 0, time INTEGER DEFAULT 480, pos INTEGER)");
        seedDaily(db, "Verso Diario", allBooks(), 1);
        seedDaily(db, "Evangelio del Día", "39,40,41,42", 2);
        seedDaily(db, "Salmo Diario", "18", 3);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int a, int b) { }

    private static String allBooks() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 66; i++) sb.append(i > 0 ? "," : "").append(i);
        return sb.toString();
    }

    private static void seedDaily(SQLiteDatabase db, String title, String books, int pos) {
        ContentValues v = new ContentValues();
        v.put("title", title);
        v.put("books", books);
        v.put("pos", pos);
        db.insert("daily", null, v);
    }

    // ------------------------------------------------------------------ marks

    private static Mark mark(Cursor c) {
        Mark m = new Mark();
        m.book = c.getInt(0);
        m.chapter = c.getInt(1);
        m.verse = c.getInt(2);
        m.bookmark = c.getInt(3) != 0;
        m.hl = c.getInt(4);
        m.note = c.getString(5) == null ? "" : c.getString(5);
        m.bookmarkTs = c.getLong(6);
        m.hlTs = c.getLong(7);
        m.noteTs = c.getLong(8);
        return m;
    }

    private static final String COLS = "book, chapter, verse, bookmark, hl, note, bm_ts, hl_ts, note_ts";

    synchronized Map<Integer, Mark> chapterMarks(int book, int chapter) {
        Map<Integer, Mark> out = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT " + COLS + " FROM marks WHERE book=? AND chapter=?", new String[]{"" + book, "" + chapter})) {
            while (c.moveToNext()) { Mark m = mark(c); out.put(m.verse, m); }
        }
        return out;
    }

    private void ensure(SQLiteDatabase db, int b, int c, int v) {
        db.execSQL("INSERT OR IGNORE INTO marks (book, chapter, verse) VALUES (?,?,?)", new Object[]{b, c, v});
    }

    private void clean(SQLiteDatabase db, int b, int c, int v) {
        db.execSQL("DELETE FROM marks WHERE book=? AND chapter=? AND verse=? AND bookmark=0 AND hl=0 AND (note IS NULL OR note='')", new Object[]{b, c, v});
    }

    synchronized void setBookmark(int b, int c, int v, boolean on) {
        SQLiteDatabase db = getWritableDatabase();
        ensure(db, b, c, v);
        db.execSQL("UPDATE marks SET bookmark=?, bm_ts=? WHERE book=? AND chapter=? AND verse=?", new Object[]{on ? 1 : 0, System.currentTimeMillis(), b, c, v});
        clean(db, b, c, v);
    }

    synchronized void setHighlight(int b, int c, int v, int hl) {
        SQLiteDatabase db = getWritableDatabase();
        ensure(db, b, c, v);
        db.execSQL("UPDATE marks SET hl=?, hl_ts=? WHERE book=? AND chapter=? AND verse=?", new Object[]{hl, System.currentTimeMillis(), b, c, v});
        clean(db, b, c, v);
    }

    synchronized void setNote(int b, int c, int v, String note) {
        SQLiteDatabase db = getWritableDatabase();
        ensure(db, b, c, v);
        db.execSQL("UPDATE marks SET note=?, note_ts=? WHERE book=? AND chapter=? AND verse=?", new Object[]{note == null ? "" : note, System.currentTimeMillis(), b, c, v});
        clean(db, b, c, v);
    }

    /** kind 0 bookmarks, 1 highlights (hl 0 = every color), 2 notes; newest first. */
    synchronized List<Mark> list(int kind, int hl) {
        String where = kind == 0 ? "bookmark=1" : kind == 1 ? (hl > 0 ? "hl=" + hl : "hl>0") : "note<>''";
        String order = kind == 0 ? "bm_ts" : kind == 1 ? "hl_ts" : "note_ts";
        List<Mark> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT " + COLS + " FROM marks WHERE " + where + " ORDER BY " + order + " DESC", null)) {
            while (c.moveToNext()) out.add(mark(c));
        }
        return out;
    }

    // ------------------------------------------------------------------ searches and recent chapters

    synchronized void addSearch(String q) {
        q = q.trim();
        if (q.isEmpty()) return;
        getWritableDatabase().execSQL("INSERT OR REPLACE INTO searches (q, ts) VALUES (?,?)", new Object[]{q, System.currentTimeMillis()});
    }

    synchronized List<String> searches(String prefix, int limit) {
        List<String> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT q FROM searches WHERE q LIKE ? ORDER BY ts DESC LIMIT " + limit, new String[]{prefix + "%"})) {
            while (c.moveToNext()) out.add(c.getString(0));
        }
        return out;
    }

    synchronized void clearSearches() { getWritableDatabase().execSQL("DELETE FROM searches"); }

    synchronized void addRecent(int b, int c) {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("INSERT OR REPLACE INTO recent (book, chapter, ts) VALUES (?,?,?)", new Object[]{b, c, System.currentTimeMillis()});
        db.execSQL("DELETE FROM recent WHERE rowid NOT IN (SELECT rowid FROM recent ORDER BY ts DESC LIMIT 60)");
    }

    synchronized List<int[]> recent(int limit) {
        List<int[]> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT book, chapter FROM recent ORDER BY ts DESC LIMIT " + limit, null)) {
            while (c.moveToNext()) out.add(new int[]{c.getInt(0), c.getInt(1)});
        }
        return out;
    }

    synchronized void clearRecent() { getWritableDatabase().execSQL("DELETE FROM recent"); }

    // ------------------------------------------------------------------ reading plans

    /** {mode, startDay, notify, time} or null when the plan has not been started. */
    synchronized int[] planState(int plan) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT mode, start_day, notify, time FROM plan_state WHERE plan=?", new String[]{"" + plan})) {
            return c.moveToFirst() ? new int[]{c.getInt(0), c.getInt(1), c.getInt(2), c.getInt(3)} : null;
        }
    }

    synchronized void startPlan(int plan, int mode, long startDay) {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("DELETE FROM plan_view WHERE plan=?", new Object[]{plan});
        db.execSQL("INSERT OR REPLACE INTO plan_state (plan, mode, start_day, notify, time) VALUES (?,?,?,0,480)", new Object[]{plan, mode, startDay});
    }

    synchronized void stopPlan(int plan) {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("DELETE FROM plan_view WHERE plan=?", new Object[]{plan});
        db.execSQL("DELETE FROM plan_state WHERE plan=?", new Object[]{plan});
    }

    synchronized void planNotify(int plan, boolean on, int time) {
        getWritableDatabase().execSQL("UPDATE plan_state SET notify=?, time=? WHERE plan=?", new Object[]{on ? 1 : 0, time, plan});
    }

    synchronized void planView(int plan, int mode, int day, int book, int chapter, boolean on) {
        SQLiteDatabase db = getWritableDatabase();
        if (on) db.execSQL("INSERT OR IGNORE INTO plan_view (plan, mode, day, book, chapter) VALUES (?,?,?,?,?)", new Object[]{plan, mode, day, book, chapter});
        else db.execSQL("DELETE FROM plan_view WHERE plan=? AND mode=? AND day=? AND book=? AND chapter=?", new Object[]{plan, mode, day, book, chapter});
    }

    /** Chapters already read, as "day:book:chapter". */
    synchronized java.util.Set<String> planViewed(int plan, int mode) {
        java.util.Set<String> out = new java.util.HashSet<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT day, book, chapter FROM plan_view WHERE plan=? AND mode=?", new String[]{"" + plan, "" + mode})) {
            while (c.moveToNext()) out.add(c.getInt(0) + ":" + c.getInt(1) + ":" + c.getInt(2));
        }
        return out;
    }

    // ------------------------------------------------------------------ daily verses

    private static Daily daily(Cursor c) {
        Daily d = new Daily();
        d.id = c.getLong(0);
        d.title = c.getString(1);
        for (String s : c.getString(2).split(",")) if (!s.isEmpty()) d.books.add(Integer.parseInt(s));
        d.verse = c.getString(3) == null ? "" : c.getString(3);
        d.day = c.getLong(4);
        d.notify = c.getInt(5) != 0;
        d.time = c.getInt(6);
        return d;
    }

    synchronized List<Daily> dailies() {
        List<Daily> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT id, title, books, verse, day, notify, time FROM daily ORDER BY pos, id", null)) {
            while (c.moveToNext()) out.add(daily(c));
        }
        return out;
    }

    synchronized Daily daily(long id) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT id, title, books, verse, day, notify, time FROM daily WHERE id=?", new String[]{"" + id})) {
            return c.moveToFirst() ? daily(c) : null;
        }
    }

    synchronized long saveDaily(Daily d) {
        ContentValues v = new ContentValues();
        v.put("title", d.title);
        StringBuilder sb = new StringBuilder();
        for (int b : d.books) sb.append(sb.length() > 0 ? "," : "").append(b);
        v.put("books", sb.toString());
        v.put("verse", d.verse);
        v.put("day", d.day);
        v.put("notify", d.notify ? 1 : 0);
        v.put("time", d.time);
        SQLiteDatabase db = getWritableDatabase();
        if (d.id > 0) { db.update("daily", v, "id=?", new String[]{"" + d.id}); return d.id; }
        v.put("pos", 100 + dailies().size());
        return db.insert("daily", null, v);
    }

    synchronized void deleteDaily(long id) { getWritableDatabase().delete("daily", "id=?", new String[]{"" + id}); }

    synchronized void wipe(boolean marks, boolean plans, boolean dailies, boolean history) {
        SQLiteDatabase db = getWritableDatabase();
        if (marks) db.execSQL("DELETE FROM marks");
        if (plans) { db.execSQL("DELETE FROM plan_view"); db.execSQL("DELETE FROM plan_state"); }
        if (dailies) db.execSQL("DELETE FROM daily");
        if (history) { db.execSQL("DELETE FROM searches"); db.execSQL("DELETE FROM recent"); }
    }

    SQLiteDatabase raw() { return getWritableDatabase(); }
}
