package com.nomi.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Reading & listening footprint (浏览记录), stored locally only. */
public final class History {

    private static final String NAME = "nomi_history";
    private static final String KEY = "history";
    private static final int MAX = 200;

    public static class Entry {
        public String bookId = "";
        public String bookTitle = "";
        public String chapterTitle = "";
        public String type = "read"; // "read" | "listen"
        public int chapter = 0;
        public int seg = 0;
        public long at = 0L;

        JSONObject toJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("bookId", bookId);
                o.put("bookTitle", bookTitle);
                o.put("chapterTitle", chapterTitle);
                o.put("type", type);
                o.put("chapter", chapter);
                o.put("seg", seg);
                o.put("at", at);
                return o;
            } catch (Exception e) {
                return new JSONObject();
            }
        }

        static Entry fromJson(JSONObject o) {
            Entry e = new Entry();
            e.bookId = o.optString("bookId");
            e.bookTitle = o.optString("bookTitle");
            e.chapterTitle = o.optString("chapterTitle");
            e.type = o.optString("type", "read");
            e.chapter = o.optInt("chapter");
            e.seg = o.optInt("seg");
            e.at = o.optLong("at");
            return e;
        }
    }

    private History() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    private static List<Entry> load(Context c) {
        List<Entry> out = new ArrayList<>();
        String raw = sp(c).getString(KEY, "");
        if (raw != null && raw.length() > 0) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) {
                        out.add(Entry.fromJson(o));
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static void save(Context c, List<Entry> list) {
        JSONArray arr = new JSONArray();
        for (int i = 0; i < list.size() && i < MAX; i++) {
            arr.put(list.get(i).toJson());
        }
        sp(c).edit().putString(KEY, arr.toString()).apply();
    }

    public static synchronized void record(Context c, String bookId, String bookTitle, int chapter, int seg,
                                           String chapterTitle, String type) {
        if (bookId == null || bookId.length() == 0) {
            return;
        }
        String ty = "listen".equals(type) ? "listen" : "read";
        List<Entry> all = load(c);
        List<Entry> keep = new ArrayList<>();
        for (Entry e : all) {
            if (!(e.bookId.equals(bookId) && e.chapter == chapter && e.type.equals(ty))) {
                keep.add(e);
            }
        }
        Entry n = new Entry();
        n.bookId = bookId;
        n.bookTitle = bookTitle == null ? "" : bookTitle;
        n.chapterTitle = chapterTitle == null ? "" : chapterTitle;
        n.chapter = Math.max(0, chapter);
        n.seg = Math.max(0, seg);
        n.type = ty;
        n.at = System.currentTimeMillis();
        keep.add(0, n);
        save(c, keep);
    }

    public static synchronized List<Entry> list(Context c) {
        List<Entry> all = load(c);
        List<Entry> out = new ArrayList<>();
        for (Entry e : all) {
            int at = 0;
            while (at < out.size() && out.get(at).at >= e.at) {
                at++;
            }
            out.add(at, e);
        }
        return out;
    }

    public static synchronized void clear(Context c) {
        sp(c).edit().remove(KEY).apply();
    }

    public static synchronized JSONArray exportJson(Context c) {
        JSONArray arr = new JSONArray();
        for (Entry e : list(c)) {
            arr.put(e.toJson());
        }
        return arr;
    }

    public static synchronized void importJson(Context c, JSONArray arr) {
        if (arr == null) {
            return;
        }
        List<Entry> all = load(c);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            Entry in = Entry.fromJson(o);
            if (in.bookId.length() == 0) {
                continue;
            }
            boolean merged = false;
            for (Entry e : all) {
                if (e.bookId.equals(in.bookId) && e.chapter == in.chapter && e.type.equals(in.type)) {
                    if (in.at > e.at) {
                        e.at = in.at;
                        e.seg = in.seg;
                        e.chapterTitle = in.chapterTitle;
                        e.bookTitle = in.bookTitle;
                    }
                    merged = true;
                    break;
                }
            }
            if (!merged) {
                all.add(in);
            }
        }
        List<Entry> sorted = new ArrayList<>();
        for (Entry e : all) {
            int at = 0;
            while (at < sorted.size() && sorted.get(at).at >= e.at) {
                at++;
            }
            sorted.add(at, e);
        }
        save(c, sorted);
    }
}
