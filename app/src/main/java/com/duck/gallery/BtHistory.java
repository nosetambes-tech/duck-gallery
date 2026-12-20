package com.duck.gallery;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Record of Bluetooth transfers. Removing an entry never touches the files themselves. */
final class BtHistory {
    private BtHistory() { }

    static final class Rec {
        String id = "", name = "", path = "", device = "";
        boolean sent;
        long size, time;
        int status;
    }

    private static File file() { return new File(Store.HOME, "bt/history.json"); }

    static synchronized List<Rec> all() {
        List<Rec> out = new ArrayList<>();
        try {
            File f = file();
            if (!f.isFile()) return out;
            byte[] b = new byte[(int) f.length()];
            try (DataInputStream in = new DataInputStream(new FileInputStream(f))) { in.readFully(b); }
            JSONArray a = new JSONArray(new String(b, StandardCharsets.UTF_8));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Rec r = new Rec();
                r.id = o.optString("id");
                r.name = o.optString("name");
                r.path = o.optString("path");
                r.device = o.optString("device");
                r.sent = o.optBoolean("sent");
                r.size = o.optLong("size");
                r.time = o.optLong("time");
                r.status = o.optInt("status");
                out.add(r);
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static void save(List<Rec> l) {
        try {
            JSONArray a = new JSONArray();
            for (Rec r : l) a.put(new JSONObject().put("id", r.id).put("name", r.name).put("path", r.path)
                    .put("device", r.device).put("sent", r.sent).put("size", r.size).put("time", r.time).put("status", r.status));
            File f = file();
            f.getParentFile().mkdirs();
            try (OutputStream o = new FileOutputStream(f)) { o.write(a.toString().getBytes(StandardCharsets.UTF_8)); }
        } catch (Exception ignored) { }
    }

    /** Newest first. */
    static synchronized void add(boolean sent, String name, String path, String device, long size, int status) {
        List<Rec> l = all();
        Rec r = new Rec();
        r.id = Long.toHexString(System.nanoTime());
        r.sent = sent;
        r.name = name;
        r.path = path == null ? "" : path;
        r.device = device;
        r.size = size;
        r.status = status;
        r.time = System.currentTimeMillis();
        l.add(0, r);
        while (l.size() > 500) l.remove(l.size() - 1);
        save(l);
    }

    static synchronized void remove(String id) {
        List<Rec> l = all();
        for (int i = 0; i < l.size(); i++) if (l.get(i).id.equals(id)) { l.remove(i); break; }
        save(l);
    }

    static synchronized void clear() { save(new ArrayList<>()); }
}
