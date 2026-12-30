package com.nomi.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v1.3 在线音乐曲库（合规重构）：
 * <ul>
 *   <li>彻底移除 30 秒试听源，不再抓取任何商业音乐平台非官方接口；商业流行歌由「本地音频导入 + 联网匹配 .lrc」承接。</li>
 *   <li>保底层：内置 CC0 / Public Domain 助眠精选歌单（Musopen Chopin 全集 + Freesound CC0 雨声），打开即播、完整曲目。</li>
 *   <li>搜索扩展层：Jamendo 官方 API v3（Client ID 可配置；自动过滤 CC BY-NC 非商用曲目；展示作者署名与 CC 协议）。</li>
 *   <li>古典补充层：Internet Archive 古典公版 / Musopen 专题（免 Key，过滤短音效与杂乱录音，仅保留 ≥ 90 秒的 MP3）。</li>
 * </ul>
 * 所有曲目都是完整音轨；加入资产时在音乐信息页展示来源站点、作者署名与许可协议。
 */
public final class OnlineMusic {

    /** 页面默认展示的场景分类标签。 */
    public static final String[] SCENES = {"助眠", "钢琴", "古典", "Lo-fi 伴读", "自然白噪音"};

    private OnlineMusic() {
    }

    public static String sceneQuery(String scene) {
        if ("钢琴".equals(scene)) {
            return "piano";
        }
        if ("古典".equals(scene)) {
            return "classical";
        }
        if ("Lo-fi 伴读".equals(scene)) {
            return "lofi";
        }
        if ("自然白噪音".equals(scene)) {
            return "rain";
        }
        return "sleep piano";
    }

    /** Jamendo fuzzytags（未填写搜索词时按场景标签浏览）。 */
    public static String sceneTag(String scene) {
        if ("钢琴".equals(scene)) {
            return "piano";
        }
        if ("古典".equals(scene)) {
            return "classical";
        }
        if ("Lo-fi 伴读".equals(scene)) {
            return "lofi";
        }
        if ("自然白噪音".equals(scene)) {
            return "relaxing";
        }
        return "sleep";
    }

    // ------------------------------------------------------------------ 保底层：CC0 / 公版精选

    private static Community.Resource pd(String id, String title, String author, String source, String license,
                                         String desc, String url, String meta, String cover) {
        Community.Resource r = new Community.Resource();
        r.id = id;
        r.title = title;
        r.author = author;
        r.type = "音频";
        r.source = source;
        r.license = license;
        r.desc = desc;
        r.downloadUrl = url;
        r.previewUrl = sourceUrl(id);
        r.metaLine = meta;
        r.coverUrl = cover;
        r.rating = 0;
        return r;
    }

    private static String sourceUrl(String id) {
        if (id != null && id.startsWith("om-chopin")) {
            return "https://archive.org/details/musopen-chopin";
        }
        if (id != null && id.startsWith("om-rain-")) {
            return "https://archive.org/details/" + id.substring(3);
        }
        return "";
    }

    /**
     * 内置精选助眠歌单（全部 CC0 / Public Domain，免署名、可商用、完整曲目，打开即播，不依赖外网搜索）。
     * 数据来源：Internet Archive 上的 Musopen《The Complete Chopin Collection》（CC0 1.0）与
     * Freesound CC0 雨声 / 公版雨声录音（经 Internet Archive 提供直链）。
     */
    public static List<Community.Resource> curated(Context c) {
        List<Community.Resource> list = new ArrayList<>();
        String chopin = "https://archive.org/download/musopen-chopin/";
        list.add(pd("om-chopin-nocturne15", "夜曲 Op.15 No.1 · F 大调（Nocturne Op. 15 no. 1 In F major）", "肖邦 / Musopen", "Internet Archive · Musopen 精选", "CC0 1.0 · Public Domain",
                "助眠 钢琴 古典 · 肖邦夜曲全集 CC0 公版录音，完整曲目，适合睡前循环。",
                chopin + "Nocturne%20Op.%2015%20no.%201%20In%20F%20major.mp3",
                "时长 05:05 · 专辑《The Complete Chopin Collection》· CC0 免署名", "https://archive.org/services/img/musopen-chopin"));
        list.add(pd("om-chopin-nocturne27", "夜曲 Op.27 No.1 · 升 C 小调（Nocturne Op. 27 no. 1 in C sharp minor）", "肖邦 / Musopen", "Internet Archive · Musopen 精选", "CC0 1.0 · Public Domain",
                "助眠 钢琴 古典 · 缓慢宁静的夜曲，适合伴读与入睡。",
                chopin + "Nocturne%20Op.%2027%20no.%201%20in%20C%20sharp%20minor.mp3",
                "时长 05:52 · 专辑《The Complete Chopin Collection》· CC0 免署名", "https://archive.org/services/img/musopen-chopin"));
        list.add(pd("om-chopin-nocturne55", "夜曲 Op.55 No.2 · 降 E 大调（Nocturne Op. 55 no. 2 in E flat major）", "肖邦 / Musopen", "Internet Archive · Musopen 精选", "CC0 1.0 · Public Domain",
                "助眠 钢琴 古典 · 轻柔抒情的夜曲，适合睡前放松。",
                chopin + "Nocturne%20Op.%2055%20no.%202%20in%20E%20flat%20major.mp3",
                "时长 05:09 · 专辑《The Complete Chopin Collection》· CC0 免署名", "https://archive.org/services/img/musopen-chopin"));
        list.add(pd("om-chopin-ballade1", "叙事曲 No.1 Op.23（Ballade no. 1 - Op. 23）", "肖邦 / Musopen", "Internet Archive · Musopen 精选", "CC0 1.0 · Public Domain",
                "古典 钢琴 · 肖邦经典叙事曲，完整钢琴独奏。",
                chopin + "Ballade%20no.%201%20-%20Op.%2023.mp3",
                "时长 10:13 · 专辑《The Complete Chopin Collection》· CC0 免署名", "https://archive.org/services/img/musopen-chopin"));
        list.add(pd("om-chopin-fantaisie", "幻想即兴曲 Op.66（Fantasie Impromptu Op. 66）", "肖邦 / Musopen", "Internet Archive · Musopen 精选", "CC0 1.0 · Public Domain",
                "古典 钢琴 · 灵动而克制的钢琴名曲，完整曲目。",
                chopin + "Fantasie%20Impromptu%20Op.%2066.mp3",
                "时长 05:26 · 专辑《The Complete Chopin Collection》· CC0 免署名", "https://archive.org/services/img/musopen-chopin"));
        list.add(pd("om-rain-dharamshala", "Dharamshala Rain · 喜马拉雅山城雨声", "August Sandberg（Freesound CC0）", "Freesound CC0 · Internet Archive", "CC0 1.0 · Public Domain",
                "自然白噪音 助眠 · 长达 21 分钟的连绵雨声，适合整夜循环。",
                "https://archive.org/download/soundica-fs-508527-dharamshala-rain/508527__augustsandberg__dharamshala-rain.mp3",
                "时长 21:17 · Freesound #508527 · CC0 免署名", "https://archive.org/services/img/soundica-fs-508527-dharamshala-rain"));
        list.add(pd("om-rain-afternoon", "Afternoon Rain Storm · 午后暴雨", "The White Lotus Lounge Meditation Center", "Internet Archive · 公版雨声", "Public Domain Mark 1.0",
                "自然白噪音 助眠 · 午后雨声白噪音，完整录音。",
                "https://archive.org/download/AfternoonRainStorm/AfternoonRainStormonline-audio-converter.com.mp3",
                "时长 03:52 · 公版录音（Public Domain Mark 1.0）", "https://archive.org/services/img/AfternoonRainStorm"));
        list.add(pd("om-rain-sleep1", "Rain Sounds for Sleep 1 · 整夜雨声", "Leonardo Gonzalez", "Internet Archive · 公版雨声", "Public Domain Mark 1.0",
                "自然白噪音 助眠 · 超过 2 小时的整夜雨声，适合睡眠定时循环。",
                "https://archive.org/download/rain-sounds-for-sleep-1/RAIN%20SOUNDS%20FOR%20SLEEP%201.mp3",
                "时长 02:15:28 · 公版录音（Public Domain Mark 1.0）", "https://archive.org/services/img/rain-sounds-for-sleep-1"));
        return list;
    }

    // ------------------------------------------------------------------ 搜索扩展层：Jamendo 官方 API v3

    /** 判断 Jamendo 许可 URL 是否为非商用（CC BY-NC 等），代码层强制过滤。 */
    public static boolean isNonCommercial(String licenseUrl) {
        String l = licenseUrl == null ? "" : licenseUrl.toLowerCase(Locale.ROOT);
        return l.contains("by-nc") || l.contains("/nc") || l.contains("-nc") || l.contains("noncommercial");
    }

    /** 把 Jamendo / Creative Commons 许可 URL 转成可读标签，例如 CC BY 4.0 / CC BY-SA 3.0。 */
    public static String licenseLabel(String url) {
        String l = url == null ? "" : url.toLowerCase(Locale.ROOT);
        String ver = "";
        int slash = l.lastIndexOf('/');
        if (slash >= 0 && slash < l.length() - 1) {
            String tail = l.substring(slash + 1);
            if (tail.matches("[0-9.]+") || tail.matches("zero")) {
                ver = "zero".equals(tail) ? "" : " " + tail;
            }
        }
        // 部分 URL 形如 /licenses/by-nc-nd/4.0/
        if (l.contains("/licenses/")) {
            String mid = l.substring(l.indexOf("/licenses/") + 10);
            int s = mid.indexOf('/');
            if (s >= 0) {
                mid = mid.substring(0, s);
            }
            return "CC " + mid.toUpperCase(Locale.ROOT) + ver;
        }
        return url == null ? "" : url;
    }

    /**
     * Jamendo 官方 REST API v3 搜索完整曲目（mp32 完整音轨）。
     * 未配置 Client ID 时返回 false（调用方展示「未配置 Client ID」并优雅降级）。
     */
    public static boolean searchJamendo(Context c, String search, String tag, List<Community.Resource> out) {
        String clientId = Prefs.jamendoClientId(c);
        if (clientId == null || clientId.trim().length() == 0) {
            return false;
        }
        StringBuilder url = new StringBuilder("https://api.jamendo.com/v3.0/tracks/?client_id=")
                .append(enc(clientId.trim()))
                .append("&format=json&limit=12&include=musicinfo&audioformat=mp32&order=popularity_month");
        if (search != null && search.trim().length() > 0) {
            url.append("&search=").append(enc(search.trim()));
        } else if (tag != null && tag.trim().length() > 0) {
            url.append("&fuzzytags=").append(enc(tag.trim()));
        } else {
            url.append("&fuzzytags=sleep");
        }
        String body = httpGet(url.toString(), 7000);
        if (body == null) {
            return false;
        }
        try {
            JSONObject json = new JSONObject(body);
            JSONObject headers = json.optJSONObject("headers");
            if (headers != null && headers.optInt("status", 0) != 0) {
                return false;
            }
            JSONArray results = json.optJSONArray("results");
            if (results == null) {
                return true;
            }
            int added = 0;
            for (int i = 0; i < results.length() && added < 8; i++) {
                JSONObject o = results.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String audio = o.optString("audio", "").trim();
                if (!(audio.startsWith("http://") || audio.startsWith("https://"))) {
                    continue;
                }
                String licUrl = o.optString("license_ccurl", "").trim();
                // 合规红线：CC BY-NC 等非商用曲目在代码层直接过滤，不进入列表。
                if (isNonCommercial(licUrl)) {
                    continue;
                }
                String artist = o.optString("artist_name", "").trim();
                if (artist.length() == 0) {
                    continue; // 强制要求作者署名
                }
                String title = o.optString("name", "").trim();
                if (title.length() == 0) {
                    title = "独立音乐";
                }
                String album = o.optString("album_name", "").trim();
                int dur = o.optInt("duration", 0);
                String lic = licenseLabel(licUrl);
                if (lic.length() == 0) {
                    lic = "Creative Commons（见来源页）";
                }
                StringBuilder tags = new StringBuilder();
                JSONObject mi = o.optJSONObject("musicinfo");
                if (mi != null) {
                    JSONArray tg = mi.optJSONArray("tags");
                    appendTags(tags, tg);
                }
                Community.Resource r = new Community.Resource();
                r.id = "jm-" + o.optString("id", String.valueOf(i));
                r.title = title;
                r.author = artist;
                r.type = "音频";
                r.source = "Jamendo 官方 API · 独立音乐";
                r.license = lic + " · 需署名（作者：" + artist + "）";
                StringBuilder meta = new StringBuilder();
                if (album.length() > 0) {
                    meta.append("专辑《").append(clip(album, 28)).append("》");
                }
                if (dur > 0) {
                    meta.append(meta.length() > 0 ? " · " : "").append("时长 ").append(fmtDuration(dur));
                }
                if (tags.length() > 0) {
                    meta.append(meta.length() > 0 ? " · " : "").append("标签 ").append(clip(tags.toString(), 40));
                }
                r.metaLine = meta.toString();
                r.desc = "Jamendo 完整曲目 · 作者 " + clip(artist, 28) + " · 许可 " + lic
                        + (album.length() > 0 ? " · 专辑《" + clip(album, 24) + "》" : "")
                        + "；加入音频资产后可在音乐页 / 混音中完整播放，使用请遵守署名等许可要求。";
                r.downloadUrl = audio;
                r.previewUrl = o.optString("shareurl", "").trim();
                String img = o.optString("album_image", o.optString("image", "")).trim();
                if (img.startsWith("http://") || img.startsWith("https://")) {
                    r.coverUrl = img;
                }
                out.add(r);
                added++;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void appendTags(StringBuilder sb, JSONArray arr) {
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.length() && sb.length() < 60; i++) {
            String s = "";
            Object v = arr.opt(i);
            if (v instanceof String) {
                s = ((String) v).trim();
            } else if (v instanceof JSONArray) {
                s = ((JSONArray) v).optString(0, "").trim();
            } else if (v instanceof JSONObject) {
                s = ((JSONObject) v).optString("name", "").trim();
            }
            if (s.length() == 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(s);
        }
    }

    // ------------------------------------------------------------------ 古典补充层：Internet Archive 古典 / Musopen 公版专题

    /** Internet Archive 古典公版专题：限定 Musopen / classical 合集，仅保留 ≥ 90 秒的 MP3 并清洗元数据。 */
    public static boolean searchArchiveClassical(String q, List<Community.Resource> out) {
        String safe = q == null ? "" : q.replace("\"", " ").replace("\\", " ").trim();
        String kw = safe.length() == 0 ? "piano classical" : safe;
        String query = "mediatype:audio AND (collection:musopen OR subject:classical OR subject:\"classical music\" OR subject:\"public domain music\") AND (" + kw + ")";
        String url = "https://archive.org/advancedsearch.php?q=" + enc(query)
                + "&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator&fl%5B%5D=licenseurl&fl%5B%5D=collection&fl%5B%5D=downloads"
                + "&rows=10&page=1&output=json";
        String body = httpGet(url, 7000);
        if (body == null) {
            return false;
        }
        try {
            JSONObject json = new JSONObject(body);
            JSONObject resp = json.optJSONObject("response");
            JSONArray docs = resp == null ? null : resp.optJSONArray("docs");
            if (docs == null) {
                return true;
            }
            int added = 0;
            long stopAt = System.currentTimeMillis() + 5000L;
            for (int i = 0; i < docs.length() && added < 5 && System.currentTimeMillis() < stopAt; i++) {
                JSONObject d = docs.optJSONObject(i);
                if (d == null) {
                    continue;
                }
                String identifier = d.optString("identifier", "").trim();
                if (identifier.length() == 0) {
                    continue;
                }
                String metaBody = httpGet("https://archive.org/metadata/" + enc(identifier), 2800);
                if (metaBody == null) {
                    continue;
                }
                String fileName = "";
                int durSec = 0;
                try {
                    JSONObject meta = new JSONObject(metaBody);
                    JSONArray files = meta.optJSONArray("files");
                    if (files != null) {
                        int best = 0;
                        for (int k = 0; k < files.length(); k++) {
                            JSONObject f = files.optJSONObject(k);
                            if (f == null) {
                                continue;
                            }
                            String name = f.optString("name", "").trim();
                            String format = f.optString("format", "");
                            String nl = name.toLowerCase(Locale.ROOT);
                            if (name.length() == 0 || name.indexOf('/') >= 0) {
                                continue;
                            }
                            boolean isMp3 = nl.endsWith(".mp3") || format.toLowerCase(Locale.ROOT).contains("mp3");
                            if (!isMp3) {
                                continue;
                            }
                            long size = parseLong(f.optString("size", "0"));
                            if (size > 45L * 1024L * 1024L) {
                                continue;
                            }
                            int sec = parseDuration(f.optString("length", ""));
                            if (sec < 90) {
                                continue; // 过滤短音效 / 提示音 / 非音乐录音
                            }
                            // 优先选择更长、更接近完整乐章的曲目
                            if (sec > best) {
                                best = sec;
                                durSec = sec;
                                fileName = name;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (fileName.length() == 0) {
                    continue;
                }
                String title = cleanTitle(d.optString("title", "").trim());
                if (title.length() == 0) {
                    title = "古典公版曲目";
                }
                String creator = cleanCreator(d.optString("creator", ""));
                if (creator.length() == 0) {
                    creator = "Musopen / 公版演奏者";
                }
                String licUrl = d.optString("licenseurl", "").trim();
                String collection = d.optString("collection", "");
                String lic;
                if (licUrl.toLowerCase(Locale.ROOT).contains("publicdomain/zero")) {
                    lic = "CC0 1.0 · Public Domain";
                } else if (licUrl.toLowerCase(Locale.ROOT).contains("publicdomain")) {
                    lic = "Public Domain Mark 1.0";
                } else if (collection.toLowerCase(Locale.ROOT).contains("musopen")) {
                    lic = "Public Domain（Musopen）";
                } else {
                    lic = "公开音频（以来源页授权为准）";
                }
                Community.Resource r = new Community.Resource();
                r.id = "ia-cls-" + identifier;
                r.title = title;
                r.author = clip(creator, 40);
                r.type = "音频";
                r.source = "Internet Archive · 古典公版（Musopen 等）";
                r.license = lic;
                r.metaLine = "时长 " + fmtDuration(durSec) + " · 作者 " + clip(creator, 30);
                r.desc = "古典 公版完整录音 · " + clip(creator, 30) + " · " + lic
                        + "；已在检索阶段过滤短音效与非音乐录音，加入音频资产后可完整播放。";
                r.downloadUrl = "https://archive.org/download/" + enc(identifier) + "/" + enc(fileName);
                r.previewUrl = "https://archive.org/details/" + enc(identifier);
                r.coverUrl = "https://archive.org/services/img/" + enc(identifier);
                out.add(r);
                added++;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String cleanTitle(String t) {
        String s = t == null ? "" : t.trim();
        if (s.toUpperCase(Locale.ROOT).startsWith("MUSOPEN:")) {
            s = s.substring(8).trim();
        }
        s = s.replaceAll("\\s+", " ");
        s = s.replaceAll("\\((Compressed|Lossless|Premix)\\)", "").trim();
        return clip(s, 60);
    }

    private static String cleanCreator(String c) {
        String s = c == null ? "" : c.replace("[", "").replace("]", "").replace("\"", "").trim();
        if (s.startsWith("http")) {
            s = "";
        }
        s = s.replaceAll("\\s+", " ");
        return clip(s, 40);
    }

    /** 解析 "mm:ss" / "hh:mm:ss" / 秒数为秒。 */
    static int parseDuration(String s) {
        if (s == null) {
            return 0;
        }
        String t = s.trim();
        try {
            if (t.indexOf(':') < 0) {
                return (int) Math.round(Double.parseDouble(t));
            }
            String[] parts = t.split(":");
            double sec = 0;
            for (String p : parts) {
                sec = sec * 60 + Double.parseDouble(p.trim());
            }
            return (int) Math.round(sec);
        } catch (Throwable e) {
            return 0;
        }
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s == null ? "0" : s.trim());
        } catch (Throwable e) {
            return 0L;
        }
    }

    static String fmtDuration(int sec) {
        if (sec <= 0) {
            return "--:--";
        }
        int h = sec / 3600;
        int m = (sec % 3600) / 60;
        int s = sec % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8").replace("+", "%20");
        } catch (Throwable t) {
            return s == null ? "" : s;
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
            if (conn.getResponseCode() / 100 != 2) {
                return null;
            }
            InputStream in = conn.getInputStream();
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null && sb.length() < 1500000) {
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
