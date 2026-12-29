package com.nomi.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * v1.1.0 音乐歌单与排序持久化（filesDir/music_playlists.json）。
 * <ul>
 *   <li>内置歌单 {@link #DEFAULT_ID}「全部音乐」包含 music 目录内全部音频，支持自定义顺序；
 *       新导入的音频自动追加到末尾。</li>
 *   <li>自定义歌单（id/name/tracks）只包含用户显式加入的曲目，可新建 / 重命名 / 删除 / 增删曲目 / 拖动排序。</li>
 *   <li>当前活动歌单保存在 {@link Prefs#musicPlaylist(Context)}，播放队列按活动歌单构建。</li>
 * </ul>
 */
public final class MusicStore {

    public static final String DEFAULT_ID = "all";
    public static final String DEFAULT_NAME = "全部音乐";
    private static final String FILE = "music_playlists.json";

    public static class Playlist {
        public String id = "";
        public String name = "";
        public boolean builtin = false;
    }

    private MusicStore() {
    }

    private static synchronized JSONObject load(Context c) {
        JSONObject root = new JSONObject();
        if (c == null) {
            return root;
        }
        try {
            File f = new File(c.getApplicationContext().getFilesDir(), FILE);
            if (f.exists() && f.length() > 0) {
                String raw = Library.readText(f);
                if (raw != null && raw.trim().length() > 0) {
                    root = new JSONObject(raw);
                }
            }
        } catch (Throwable ignored) {
        }
        if (root.optJSONArray("custom") == null) {
            try {
                root.put("custom", new JSONArray());
            } catch (Throwable ignored) {
            }
        }
        if (root.optJSONArray("playlists") == null) {
            try {
                root.put("playlists", new JSONArray());
            } catch (Throwable ignored) {
            }
        }
        return root;
    }

    private static synchronized void save(Context c, JSONObject root) {
        if (c == null || root == null) {
            return;
        }
        try {
            File f = new File(c.getApplicationContext().getFilesDir(), FILE);
            File tmp = new File(f.getParentFile(), FILE + ".tmp");
            OutputStream os = new FileOutputStream(tmp);
            try {
                os.write(root.toString().getBytes("UTF-8"));
            } finally {
                os.close();
            }
            if (f.exists()) {
                f.delete();
            }
            if (!tmp.renameTo(f)) {
                Library.copyFile(tmp, f);
                tmp.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static List<String> existingFiles(Context c) {
        List<String> out = new ArrayList<>();
        if (c == null) {
            return out;
        }
        File[] fs = Library.listMusic(c);
        if (fs != null) {
            for (File f : fs) {
                if (f.isFile() && f.length() > 0) {
                    out.add(f.getName());
                }
            }
        }
        Collections.sort(out);
        return out;
    }

    /** 全部音乐的当前顺序：先按保存的自定义顺序，再追加新增未排序的音轨。 */
    public static synchronized List<String> allTracks(Context c) {
        List<String> existing = existingFiles(c);
        List<String> ordered = new ArrayList<>();
        JSONArray custom = load(c).optJSONArray("custom");
        if (custom != null) {
            for (int i = 0; i < custom.length(); i++) {
                String n = custom.optString(i, "");
                if (n.length() > 0 && existing.contains(n) && !ordered.contains(n)) {
                    ordered.add(n);
                }
            }
        }
        for (String n : existing) {
            if (!ordered.contains(n)) {
                ordered.add(n);
            }
        }
        return ordered;
    }

    private static JSONObject findPlaylist(JSONObject root, String id) {
        JSONArray arr = root.optJSONArray("playlists");
        if (arr == null) {
            return null;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && id != null && id.equals(o.optString("id", ""))) {
                return o;
            }
        }
        return null;
    }

    public static synchronized List<Playlist> playlists(Context c) {
        List<Playlist> out = new ArrayList<>();
        Playlist all = new Playlist();
        all.id = DEFAULT_ID;
        all.name = DEFAULT_NAME;
        all.builtin = true;
        out.add(all);
        JSONArray arr = load(c).optJSONArray("playlists");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Playlist p = new Playlist();
                p.id = o.optString("id", "");
                p.name = o.optString("name", "");
                if (p.id.length() == 0 || p.name.length() == 0) {
                    continue;
                }
                out.add(p);
            }
        }
        return out;
    }

    public static synchronized String playlistName(Context c, String id) {
        for (Playlist p : playlists(c)) {
            if (p.id.equals(id)) {
                return p.name;
            }
        }
        return DEFAULT_NAME;
    }

    public static synchronized boolean exists(Context c, String id) {
        if (DEFAULT_ID.equals(id)) {
            return true;
        }
        for (Playlist p : playlists(c)) {
            if (p.id.equals(id)) {
                return true;
            }
        }
        return false;
    }

    /** 当前活动歌单 id（不存在时回退到「全部音乐」）。 */
    public static String activeId(Context c) {
        String id = Prefs.musicPlaylist(c);
        return exists(c, id) ? id : DEFAULT_ID;
    }

    public static synchronized List<String> tracks(Context c, String playlistId) {
        if (playlistId == null || DEFAULT_ID.equals(playlistId)) {
            return allTracks(c);
        }
        List<String> existing = existingFiles(c);
        List<String> out = new ArrayList<>();
        JSONObject p = findPlaylist(load(c), playlistId);
        if (p == null) {
            return out;
        }
        JSONArray arr = p.optJSONArray("tracks");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String n = arr.optString(i, "");
                if (n.length() > 0 && existing.contains(n) && !out.contains(n)) {
                    out.add(n);
                }
            }
        }
        return out;
    }

    /** 把曲目从一个位置移动到另一个位置并保存（playlistId=all 时保存全局自定义顺序）。 */
    public static synchronized void reorder(Context c, String playlistId, int from, int to) {
        if (c == null) {
            return;
        }
        List<String> list = new ArrayList<>(DEFAULT_ID.equals(playlistId) || playlistId == null
                ? allTracks(c) : tracks(c, playlistId));
        if (from < 0 || from >= list.size() || to < 0 || to >= list.size() || from == to) {
            return;
        }
        String moved = list.remove(from);
        list.add(to, moved);
        JSONObject root = load(c);
        try {
            if (DEFAULT_ID.equals(playlistId) || playlistId == null) {
                JSONArray arr = new JSONArray();
                for (String n : list) {
                    arr.put(n);
                }
                root.put("custom", arr);
            } else {
                JSONObject p = findPlaylist(root, playlistId);
                if (p == null) {
                    return;
                }
                JSONArray arr = new JSONArray();
                for (String n : list) {
                    arr.put(n);
                }
                p.put("tracks", arr);
            }
            save(c, root);
        } catch (Throwable ignored) {
        }
    }

    /** 直接保存某个歌单的完整顺序（拖动结束后调用；只保留仍存在的曲目）。 */
    public static synchronized void setOrder(Context c, String playlistId, List<String> ordered) {
        if (c == null || ordered == null) {
            return;
        }
        List<String> existing = existingFiles(c);
        JSONArray arr = new JSONArray();
        for (String n : ordered) {
            if (n != null && existing.contains(n)) {
                arr.put(n);
            }
        }
        JSONObject root = load(c);
        try {
            if (DEFAULT_ID.equals(playlistId) || playlistId == null) {
                root.put("custom", arr);
            } else {
                JSONObject p = findPlaylist(root, playlistId);
                if (p == null) {
                    return;
                }
                p.put("tracks", arr);
            }
            save(c, root);
        } catch (Throwable ignored) {
        }
    }

    public static synchronized String createPlaylist(Context c, String name) {
        String clean = name == null ? "" : name.trim();
        if (clean.length() == 0) {
            clean = "新歌单";
        }
        if (clean.length() > 40) {
            clean = clean.substring(0, 40);
        }
        JSONObject root = load(c);
        String id = "pl_" + System.currentTimeMillis();
        try {
            JSONArray arr = root.optJSONArray("playlists");
            if (arr == null) {
                arr = new JSONArray();
                root.put("playlists", arr);
            }
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", clean);
            o.put("tracks", new JSONArray());
            arr.put(o);
            save(c, root);
        } catch (Throwable ignored) {
        }
        return id;
    }

    public static synchronized void renamePlaylist(Context c, String id, String name) {
        if (id == null || DEFAULT_ID.equals(id)) {
            return;
        }
        String clean = name == null ? "" : name.trim();
        if (clean.length() == 0) {
            return;
        }
        JSONObject root = load(c);
        JSONObject p = findPlaylist(root, id);
        if (p == null) {
            return;
        }
        try {
            p.put("name", clean);
            save(c, root);
        } catch (Throwable ignored) {
        }
    }

    public static synchronized void deletePlaylist(Context c, String id) {
        if (id == null || DEFAULT_ID.equals(id)) {
            return;
        }
        JSONObject root = load(c);
        JSONArray arr = root.optJSONArray("playlists");
        if (arr == null) {
            return;
        }
        JSONArray keep = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && !id.equals(o.optString("id", ""))) {
                keep.put(o);
            }
        }
        try {
            root.put("playlists", keep);
            save(c, root);
        } catch (Throwable ignored) {
        }
        if (id.equals(Prefs.musicPlaylist(c))) {
            Prefs.setMusicPlaylist(c, DEFAULT_ID);
        }
    }

    public static synchronized void addTrack(Context c, String playlistId, String trackName) {
        if (c == null || playlistId == null || trackName == null || trackName.length() == 0
                || DEFAULT_ID.equals(playlistId)) {
            return;
        }
        JSONObject root = load(c);
        JSONObject p = findPlaylist(root, playlistId);
        if (p == null) {
            return;
        }
        try {
            JSONArray arr = p.optJSONArray("tracks");
            if (arr == null) {
                arr = new JSONArray();
                p.put("tracks", arr);
            }
            for (int i = 0; i < arr.length(); i++) {
                if (trackName.equals(arr.optString(i, ""))) {
                    return;
                }
            }
            arr.put(trackName);
            save(c, root);
        } catch (Throwable ignored) {
        }
    }

    public static synchronized void removeTrack(Context c, String playlistId, String trackName) {
        if (c == null || playlistId == null || trackName == null || DEFAULT_ID.equals(playlistId)) {
            return;
        }
        JSONObject root = load(c);
        JSONObject p = findPlaylist(root, playlistId);
        if (p == null) {
            return;
        }
        try {
            JSONArray arr = p.optJSONArray("tracks");
            JSONArray keep = new JSONArray();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String n = arr.optString(i, "");
                    if (!trackName.equals(n)) {
                        keep.put(n);
                    }
                }
            }
            p.put("tracks", keep);
            save(c, root);
        } catch (Throwable ignored) {
        }
    }

    /** 删除本地音频时同步清理所有歌单引用与「全部音乐」自定义顺序。 */
    public static synchronized void forgetTrack(Context c, String trackName) {
        if (c == null || trackName == null || trackName.length() == 0) {
            return;
        }
        JSONObject root = load(c);
        try {
            JSONArray custom = root.optJSONArray("custom");
            if (custom != null) {
                JSONArray keep = new JSONArray();
                for (int i = 0; i < custom.length(); i++) {
                    String n = custom.optString(i, "");
                    if (!trackName.equals(n)) {
                        keep.put(n);
                    }
                }
                root.put("custom", keep);
            }
            JSONArray arr = root.optJSONArray("playlists");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) {
                        continue;
                    }
                    JSONArray ts = o.optJSONArray("tracks");
                    if (ts == null) {
                        continue;
                    }
                    JSONArray keep = new JSONArray();
                    for (int j = 0; j < ts.length(); j++) {
                        String n = ts.optString(j, "");
                        if (!trackName.equals(n)) {
                            keep.put(n);
                        }
                    }
                    o.put("tracks", keep);
                }
            }
            save(c, root);
        } catch (Throwable ignored) {
        }
    }
}
