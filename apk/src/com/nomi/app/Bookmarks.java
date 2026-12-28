package com.nomi.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Local memory bookmarks (book + chapter + segment + a snippet + optional note). Stored on device only. */
public final class Bookmarks {

    private static final String NAME = "nomi_bookmarks";
    private static final String KEY = "items";

    public static class Bookmark {
        public String id = "";
        public String bookId = "";
        public String bookTitle = "";
        public String chapterTitle = "";
        public String text = "";
        public String note = "";
        public int chapter = 0;
        public int seg = 0;
        public long createdAt = 0L;

        JSONObject toJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("id", id);
                o.put("bookId", bookId);
                o.put("bookTitle", bookTitle);
                o.put("chapterTitle", chapterTitle);
                o.put("text", text);
                o.put("note", note);
                o.put("chapter", chapter);
                o.put("seg", seg);
                o.put("createdAt", createdAt);
                return o;
            } catch (Exception e) {
                return new JSONObject();
            }
        }

        static Bookmark fromJson(JSONObject o) {
            Bookmark b = new Bookmark();
            b.id = o.optString("id");
            b.bookId = o.optString("bookId");
            b.bookTitle = o.optString("bookTitle");
            b.chapterTitle = o.optString("chapterTitle");
            b.text = o.optString("text");
            b.note = o.optString("note");
            b.chapter = o.optInt("chapter");
            b.seg = o.optInt("seg");
            b.createdAt = o.optLong("createdAt");
            return b;
        }
    }

    private static int seq = 0;

    private Bookmarks() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    private static List<Bookmark> load(Context c) {
        List<Bookmark> out = new ArrayList<>();
        String raw = sp(c).getString(KEY, "");
        if (raw != null && raw.length() > 0) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) {
                        out.add(Bookmark.fromJson(o));
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static void save(Context c, List<Bookmark> list) {
        JSONArray arr = new JSONArray();
        for (Bookmark b : list) {
            arr.put(b.toJson());
        }
        sp(c).edit().putString(KEY, arr.toString()).apply();
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    public static synchronized List<Bookmark> list(Context c) {
        List<Bookmark> all = load(c);
        // newest first (stable sort by createdAt desc)
        List<Bookmark> out = new ArrayList<>();
        for (Bookmark b : all) {
            int at = 0;
            while (at < out.size() && out.get(at).createdAt >= b.createdAt) {
                at++;
            }
            out.add(at, b);
        }
        return out;
    }

    public static synchronized List<Bookmark> listForBook(Context c, String bookId) {
        List<Bookmark> out = new ArrayList<>();
        for (Bookmark b : list(c)) {
            if (b.bookId.equals(bookId)) {
                out.add(b);
            }
        }
        return out;
    }

    public static synchronized boolean has(Context c, String bookId, int chapter, int seg) {
        for (Bookmark b : load(c)) {
            if (b.bookId.equals(bookId) && b.chapter == chapter && b.seg == seg) {
                return true;
            }
        }
        return false;
    }

    public static synchronized Bookmark add(Context c, String bookId, String bookTitle, int chapter, int seg,
                                            String chapterTitle, String text, String note) {
        List<Bookmark> all = load(c);
        for (Bookmark b : all) {
            if (b.bookId.equals(bookId == null ? "" : bookId) && b.chapter == chapter && b.seg == seg) {
                b.text = clip(text, 200);
                b.note = note == null ? "" : note;
                if (bookTitle != null && bookTitle.length() > 0) {
                    b.bookTitle = bookTitle;
                }
                if (chapterTitle != null && chapterTitle.length() > 0) {
                    b.chapterTitle = chapterTitle;
                }
                b.createdAt = System.currentTimeMillis();
                save(c, all);
                return b;
            }
        }
        Bookmark b = new Bookmark();
        b.id = "bm" + System.currentTimeMillis() + "_" + (++seq);
        b.bookId = bookId == null ? "" : bookId;
        b.bookTitle = bookTitle == null ? "" : bookTitle;
        b.chapterTitle = chapterTitle == null ? "" : chapterTitle;
        b.text = clip(text, 200);
        b.note = note == null ? "" : note;
        b.chapter = Math.max(0, chapter);
        b.seg = Math.max(0, seg);
        b.createdAt = System.currentTimeMillis();
        all.add(b);
        save(c, all);
        return b;
    }

    public static synchronized void remove(Context c, String id) {
        if (id == null) {
            return;
        }
        List<Bookmark> all = load(c);
        List<Bookmark> keep = new ArrayList<>();
        for (Bookmark b : all) {
            if (!id.equals(b.id)) {
                keep.add(b);
            }
        }
        save(c, keep);
    }

    public static synchronized void removeAt(Context c, String bookId, int chapter, int seg) {
        List<Bookmark> all = load(c);
        List<Bookmark> keep = new ArrayList<>();
        for (Bookmark b : all) {
            if (!(b.bookId.equals(bookId) && b.chapter == chapter && b.seg == seg)) {
                keep.add(b);
            }
        }
        save(c, keep);
    }

    public static synchronized void updateNote(Context c, String id, String note) {
        List<Bookmark> all = load(c);
        for (Bookmark b : all) {
            if (b.id.equals(id)) {
                b.note = note == null ? "" : note;
                break;
            }
        }
        save(c, all);
    }

    public static synchronized void clear(Context c) {
        sp(c).edit().remove(KEY).apply();
    }

    public static synchronized JSONArray exportJson(Context c) {
        JSONArray arr = new JSONArray();
        for (Bookmark b : list(c)) {
            arr.put(b.toJson());
        }
        return arr;
    }

    public static synchronized int importJson(Context c, JSONArray arr) {
        if (arr == null) {
            return 0;
        }
        List<Bookmark> all = load(c);
        int changed = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            Bookmark in;
            try {
                in = Bookmark.fromJson(o);
            } catch (Throwable t) {
                continue;
            }
            if (in.id.length() == 0 || in.bookId.length() == 0) {
                continue;
            }
            Bookmark hit = null;
            for (Bookmark b : all) {
                if (b.id.equals(in.id) || (b.bookId.equals(in.bookId) && b.chapter == in.chapter && b.seg == in.seg)) {
                    hit = b;
                    break;
                }
            }
            if (hit == null) {
                all.add(in);
                changed++;
            } else if (in.createdAt > hit.createdAt) {
                all.remove(hit);
                all.add(in);
                changed++;
            }
        }
        if (changed > 0) {
            save(c, all);
        }
        return changed;
    }
}
