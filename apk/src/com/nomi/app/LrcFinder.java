package com.nomi.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * v0.9.3 在线歌词匹配（仅在用户播放 / 查看音乐且本地没有歌词时触发，也可手动重新匹配）：
 * 按文件名中的「歌手 - 歌名」（或歌名）依次查询免费开放的歌词来源——
 * 1) LRCLIB（lrclib.net，开放歌词库，优先带时间轴的 syncedLyrics）；
 * 2) 网易云音乐公开歌词接口（中文曲库兜底）。
 * 匹配到的歌词通过 {@link MusicMeta#saveLrcText} 保存为音乐同目录下的同名 .lrc，
 * 之后与手动导入的 LRC 完全一致（时间轴高亮 / 信息页显示来源 / 可随时替换）。
 */
public final class LrcFinder {

    public interface Callback {
        void onDone(File lrc, String source, String message);
    }

    private static final Set<String> attempted = Collections.synchronizedSet(new HashSet<String>());

    private LrcFinder() {
    }

    public static boolean wasAttempted(String fileName) {
        return fileName != null && attempted.contains(fileName);
    }

    public static void markAttempted(String fileName) {
        if (fileName != null) {
            attempted.add(fileName);
        }
    }

    /** Forget the "already tried" flag (e.g. after the user replaces lyrics or wants a retry). */
    public static void forget(String fileName) {
        if (fileName != null) {
            attempted.remove(fileName);
        }
    }

    /**
     * Search lyrics for a local music file and save them as the same-name .lrc.
     * Callback is delivered on the main thread. Blocking work runs on a background thread.
     */
    public static void findAndSave(final Context c, final String audioFileName, final boolean force, final Callback cb) {
        final Handler h = new Handler(Looper.getMainLooper());
        if (c == null || audioFileName == null || audioFileName.length() == 0) {
            if (cb != null) {
                cb.onDone(null, "", "音乐文件名为空");
            }
            return;
        }
        if (!force && attempted.contains(audioFileName)) {
            if (cb != null) {
                cb.onDone(null, "", "已尝试过");
            }
            return;
        }
        attempted.add(audioFileName);
        final Context app = c.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                File saved = null;
                String src = "";
                String msg = "";
                try {
                    File audio = new File(Library.musicDir(app), audioFileName);
                    if (!audio.isFile()) {
                        throw new Exception("音乐文件不存在");
                    }
                    if (!force && MusicMeta.findLrc(audio) != null) {
                        msg = "已有歌词文件";
                    } else {
                        String[] q = queryOf(audioFileName);
                        String title = q[0];
                        String artist = q[1];
                        if (title.length() == 0) {
                            msg = "无法从文件名识别歌名";
                        } else {
                            String lrc = null;
                            try {
                                lrc = searchLrclib(title, artist);
                                if (lrc != null && lrc.trim().length() > 0) {
                                    src = "LRCLIB";
                                }
                            } catch (Throwable ignored) {
                            }
                            if (lrc == null || lrc.trim().length() == 0) {
                                try {
                                    lrc = searchNetease(title, artist);
                                    if (lrc != null && lrc.trim().length() > 0) {
                                        src = "网易云音乐";
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            if (lrc != null && lrc.trim().length() > 0) {
                                saved = MusicMeta.saveLrcText(app, audioFileName, lrc);
                            } else {
                                msg = "未找到匹配的歌词";
                            }
                        }
                    }
                } catch (Throwable t) {
                    msg = t.getMessage() == null ? t.toString() : t.getMessage();
                }
                final File fs = saved;
                final String fsrc = src;
                final String fmsg = msg;
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (cb != null) {
                            cb.onDone(fs, fsrc, fmsg);
                        }
                    }
                });
            }
        }, "nomi-lrc-find").start();
    }

    /** Parse "歌手 - 歌名.mp3" / "歌名.mp3" into {title, artist}. */
    private static String[] queryOf(String fileName) {
        String base = fileName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        base = base.replace('_', ' ').trim();
        // generated AI track copies / temp names are not searchable songs
        if (base.startsWith("AI_") || base.startsWith("arr_")) {
            return new String[]{"", ""};
        }
        String artist = "";
        String title = base;
        int sep = base.indexOf(" - ");
        if (sep > 0 && sep + 3 < base.length()) {
            artist = base.substring(0, sep).trim();
            title = base.substring(sep + 3).trim();
        }
        return new String[]{title, artist};
    }

    // ---------------------------------------------------------------- LRCLIB

    private static String searchLrclib(String title, String artist) throws Exception {
        String url = "https://lrclib.net/api/search?track_name=" + enc(title)
                + (artist.length() > 0 ? "&artist_name=" + enc(artist) : "");
        String body = httpGet(url, 7000);
        if (body == null) {
            return null;
        }
        JSONArray arr = new JSONArray(body);
        String tl = title.toLowerCase(Locale.ROOT);
        String al = artist.toLowerCase(Locale.ROOT);
        String bestSynced = null;
        int bestSyncedScore = -1;
        String bestPlain = null;
        int bestPlainScore = -1;
        int limit = Math.min(arr.length(), 10);
        for (int i = 0; i < limit; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null || o.optBoolean("instrumental", false)) {
                continue;
            }
            String tr = o.optString("trackName", "").toLowerCase(Locale.ROOT);
            String ar = o.optString("artistName", "").toLowerCase(Locale.ROOT);
            int score = 0;
            if (tr.length() > 0 && (tr.equals(tl) || tr.contains(tl) || tl.contains(tr))) {
                score += 2;
            }
            if (al.length() > 0 && ar.length() > 0 && (ar.equals(al) || ar.contains(al) || al.contains(ar))) {
                score += 2;
            }
            // normalize score so a title match alone wins over a random entry
            String sl = o.optString("syncedLyrics", "");
            String pl = o.optString("plainLyrics", "");
            if (sl != null && sl.trim().length() > 0 && score > bestSyncedScore) {
                bestSynced = sl;
                bestSyncedScore = score;
            }
            if (pl != null && pl.trim().length() > 0 && score > bestPlainScore) {
                bestPlain = pl;
                bestPlainScore = score;
            }
        }
        // Prefer time-synced lyrics; accept the first entry only when nothing scored positively.
        if (bestSynced != null && (bestSyncedScore > 0 || bestPlain == null)) {
            return bestSynced;
        }
        if (bestPlain != null && (bestPlainScore > 0 || bestSynced == null)) {
            return bestPlain;
        }
        return bestSynced != null ? bestSynced : bestPlain;
    }

    // ---------------------------------------------------------------- NetEase fallback

    private static String searchNetease(String title, String artist) throws Exception {
        String kw = (artist.length() > 0 ? artist + " " : "") + title;
        String body = httpGet("https://music.163.com/api/search/get?s=" + enc(kw) + "&type=1&limit=5&offset=0", 7000);
        if (body == null) {
            return null;
        }
        JSONObject j = new JSONObject(body);
        JSONObject result = j.optJSONObject("result");
        JSONArray songs = result == null ? null : result.optJSONArray("songs");
        if (songs == null || songs.length() == 0) {
            return null;
        }
        String tl = title.toLowerCase(Locale.ROOT);
        String al = artist.toLowerCase(Locale.ROOT);
        long bestId = -1;
        int bestScore = -1;
        for (int i = 0; i < songs.length(); i++) {
            JSONObject s = songs.optJSONObject(i);
            if (s == null) {
                continue;
            }
            String nm = s.optString("name", "").toLowerCase(Locale.ROOT);
            StringBuilder ars = new StringBuilder();
            JSONArray artists = s.optJSONArray("artists");
            if (artists != null) {
                for (int k = 0; k < artists.length(); k++) {
                    JSONObject ar = artists.optJSONObject(k);
                    if (ar != null) {
                        ars.append(ar.optString("name", "").toLowerCase(Locale.ROOT)).append(' ');
                    }
                }
            }
            String ar = ars.toString();
            int score = 0;
            if (nm.length() > 0 && (nm.equals(tl) || nm.contains(tl) || tl.contains(nm))) {
                score += 2;
            }
            if (al.length() > 0 && ar.contains(al)) {
                score += 2;
            }
            if (score > bestScore) {
                bestScore = score;
                bestId = s.optLong("id", -1L);
            }
        }
        if (bestId <= 0) {
            return null;
        }
        String lyBody = httpGet("https://music.163.com/api/song/lyric?id=" + bestId + "&lv=1&kv=1&tv=-1", 7000);
        if (lyBody == null) {
            return null;
        }
        JSONObject lo = new JSONObject(lyBody);
        JSONObject lrcObj = lo.optJSONObject("lrc");
        String lrc = lrcObj == null ? "" : lrcObj.optString("lyric", "");
        if (lrc.trim().length() == 0) {
            return null;
        }
        return lrc;
    }

    // ---------------------------------------------------------------- helpers

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8").replace("+", "%20");
        } catch (Throwable t) {
            return "";
        }
    }

    private static String httpGet(String urlStr, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(urlStr);
            conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "NomiReader/" + BuildInfo.VERSION);
            conn.setRequestProperty("Accept", "application/json, text/plain, */*");
            if (conn.getResponseCode() / 100 != 2) {
                return null;
            }
            InputStream in = conn.getInputStream();
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null && sb.length() < 300000) {
                sb.append(line).append('\n');
            }
            br.close();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
