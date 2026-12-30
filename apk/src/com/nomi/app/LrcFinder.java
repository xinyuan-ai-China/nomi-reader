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
                            // v1.1.0: try 「歌名 - 歌手」 and 「歌手 - 歌名」 both ways, plus embedded tags.
                            String[][] queries = queryCandidates(app, audio, audioFileName, q);
                            String lrc = null;
                            try {
                                lrc = searchLrclib(queries);
                                if (lrc != null && lrc.trim().length() > 0) {
                                    src = "LRCLIB";
                                }
                            } catch (Throwable ignored) {
                            }
                            // v1.2: 网易云音乐等第三方兜底来源默认关闭，仅当用户在「歌词匹配与第三方来源说明」中主动启用后才使用。
                            boolean thirdParty = Prefs.thirdPartyLyricsEnabled(app);
                            if ((lrc == null || lrc.trim().length() == 0) && thirdParty) {
                                try {
                                    lrc = searchNetease(queries);
                                    if (lrc != null && lrc.trim().length() > 0) {
                                        src = "网易云音乐";
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            if (lrc != null && lrc.trim().length() > 0) {
                                saved = MusicMeta.saveLrcText(app, audioFileName, lrc);
                            } else if (!thirdParty) {
                                msg = "未找到匹配的歌词（第三方兜底来源默认关闭，可在「歌词匹配与第三方来源说明」中主动启用）";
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

    /**
     * Build ordered {title, artist} candidates: filename interpretation(s) in both orders,
     * 「歌名 - 歌手」 and 「歌手 - 歌名」, then embedded title/artist tags (and their swap).
     */
    private static String[][] queryCandidates(Context app, File audio, String fileName, String[] fallback) {
        java.util.ArrayList<String[]> list = new java.util.ArrayList<>();
        addCandidate(list, fallback[0], fallback[1]);
        String base = fileName == null ? "" : fileName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        base = base.replace('_', ' ').trim();
        int sep = base.indexOf(" - ");
        if (sep > 0 && sep + 3 < base.length()) {
            String a = base.substring(0, sep).trim();
            String b = base.substring(sep + 3).trim();
            // A - B may be 「歌名 - 歌手」 or 「歌手 - 歌名」: try both.
            addCandidate(list, a, b);
            addCandidate(list, b, a);
        } else if (base.length() > 0) {
            addCandidate(list, base, "");
        }
        try {
            MusicMeta.Meta m = MusicMeta.read(app, audio);
            if (m != null && m.title != null && m.title.trim().length() > 0) {
                String mt = m.title.trim();
                String ma = m.artist == null ? "" : m.artist.trim();
                addCandidate(list, mt, ma);
                if (ma.length() > 0) {
                    addCandidate(list, ma, mt);
                }
            }
        } catch (Throwable ignored) {
        }
        return list.toArray(new String[0][]);
    }

    private static void addCandidate(java.util.List<String[]> list, String title, String artist) {
        if (title == null) {
            return;
        }
        String t = title.trim();
        String a = artist == null ? "" : artist.trim();
        if (t.length() == 0) {
            return;
        }
        String key = (t + "\u0001" + a).toLowerCase(Locale.ROOT);
        for (String[] x : list) {
            if ((x[0] + "\u0001" + x[1]).toLowerCase(Locale.ROOT).equals(key)) {
                return;
            }
        }
        list.add(new String[]{t, a});
    }

    /** Compare one result (track name / artist name) against one {title, artist} candidate. */
    private static int scoreMatch(String title, String artist, String trRaw, String arRaw) {
        String tl = title == null ? "" : title.toLowerCase(Locale.ROOT).trim();
        String al = artist == null ? "" : artist.toLowerCase(Locale.ROOT).trim();
        String tr = trRaw == null ? "" : trRaw.toLowerCase(Locale.ROOT).trim();
        String ar = arRaw == null ? "" : arRaw.toLowerCase(Locale.ROOT).trim();
        int score = 0;
        if (tr.length() > 0 && tl.length() > 0 && (tr.equals(tl) || tr.contains(tl) || tl.contains(tr))) {
            score += tr.equals(tl) ? 3 : 2;
        }
        if (al.length() > 0 && ar.length() > 0 && (ar.equals(al) || ar.contains(al) || al.contains(ar))) {
            score += ar.equals(al) ? 3 : 2;
        }
        return score;
    }

    private static int bestScore(String[][] queries, String tr, String ar) {
        int best = 0;
        for (String[] q : queries) {
            int s = scoreMatch(q[0], q[1], tr, ar);
            if (s > best) {
                best = s;
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- LRCLIB

    private static String searchLrclib(String[][] queries) throws Exception {
        String bestSynced = null;
        int bestSyncedScore = -1;
        String bestPlain = null;
        int bestPlainScore = -1;
        for (String[] q : queries) {
            String title = q[0];
            String artist = q[1];
            String url = "https://lrclib.net/api/search?track_name=" + enc(title)
                    + (artist.length() > 0 ? "&artist_name=" + enc(artist) : "");
            String body = httpGet(url, 7000);
            if (body == null) {
                continue;
            }
            JSONArray arr;
            try {
                arr = new JSONArray(body);
            } catch (Throwable t) {
                continue;
            }
            int limit = Math.min(arr.length(), 10);
            for (int i = 0; i < limit; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || o.optBoolean("instrumental", false)) {
                    continue;
                }
                String tr = o.optString("trackName", "");
                String ar = o.optString("artistName", "");
                int score = scoreMatch(title, artist, tr, ar);
                if (score <= 0) {
                    continue;
                }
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
        }
        // Free-text fallback (LRCLIB q=) across all candidate orders when structured search found nothing.
        if (bestSynced == null && bestPlain == null) {
            for (String[] q : queries) {
                String kw = (q[0] + " " + q[1]).trim();
                String body = httpGet("https://lrclib.net/api/search?q=" + enc(kw), 7000);
                if (body == null) {
                    continue;
                }
                JSONArray arr;
                try {
                    arr = new JSONArray(body);
                } catch (Throwable t) {
                    continue;
                }
                int limit = Math.min(arr.length(), 10);
                for (int i = 0; i < limit; i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null || o.optBoolean("instrumental", false)) {
                        continue;
                    }
                    String tr = o.optString("trackName", "");
                    String ar = o.optString("artistName", "");
                    int score = bestScore(queries, tr, ar);
                    if (score <= 0) {
                        continue;
                    }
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
            }
        }
        // Prefer time-synced lyrics; only accept entries that actually matched a candidate.
        if (bestSynced != null && bestSyncedScore > 0) {
            return bestSynced;
        }
        if (bestPlain != null && bestPlainScore > 0) {
            return bestPlain;
        }
        return null;
    }

    // ---------------------------------------------------------------- NetEase fallback

    private static String searchNetease(String[][] queries) throws Exception {
        long bestId = -1;
        int bestScore = 0;
        for (String[] q : queries) {
            String title = q[0];
            String artist = q[1];
            String kw = (artist.length() > 0 ? artist + " " : "") + title;
            String body = httpGet("https://music.163.com/api/search/get?s=" + enc(kw) + "&type=1&limit=5&offset=0", 7000);
            if (body == null) {
                continue;
            }
            JSONObject j;
            JSONArray songs;
            try {
                j = new JSONObject(body);
                JSONObject result = j.optJSONObject("result");
                songs = result == null ? null : result.optJSONArray("songs");
            } catch (Throwable t) {
                continue;
            }
            if (songs == null || songs.length() == 0) {
                continue;
            }
            for (int i = 0; i < songs.length(); i++) {
                JSONObject s = songs.optJSONObject(i);
                if (s == null) {
                    continue;
                }
                String nm = s.optString("name", "");
                StringBuilder ars = new StringBuilder();
                JSONArray artists = s.optJSONArray("artists");
                if (artists != null) {
                    for (int k = 0; k < artists.length(); k++) {
                        JSONObject ar = artists.optJSONObject(k);
                        if (ar != null) {
                            if (ars.length() > 0) {
                                ars.append(' ');
                            }
                            ars.append(ar.optString("name", ""));
                        }
                    }
                }
                int score = scoreMatch(title, artist, nm, ars.toString());
                if (score > bestScore) {
                    bestScore = score;
                    bestId = s.optLong("id", -1L);
                }
            }
            if (bestScore >= 4) {
                break; // strong match (title + artist)
            }
        }
        if (bestId <= 0 || bestScore <= 0) {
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
