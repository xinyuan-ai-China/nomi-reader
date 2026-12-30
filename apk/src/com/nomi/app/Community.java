package com.nomi.app;

import android.content.Context;
import android.net.Uri;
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
import java.io.FileOutputStream;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v2 新能力的本地数据层：发现页联网检索与收藏、评论 / 评分 / 点赞 / 回复、
 * 集锦（句子 · 章节 · 混音配方）与 AI 音乐记录。
 * 全部数据默认只保存在本机 filesDir/community.json。
 */
public final class Community {

    private static JSONObject root = null;

    private Community() {
    }

    // ---------------------------------------------------------------- models

    public static class Resource {
        public String id = "";
        public String title = "";
        public String author = "";
        public String type = "公版书"; // 公版书 / 网页文章 / 音频
        public String source = ""; // 来源站点
        public String license = ""; // 授权类型
        public String desc = "";
        public String downloadUrl = "";
        public String previewUrl = "";
        /** Optional real cover image URL fetched when adding a book to the local shelf. */
        public String coverUrl = "";
        public double rating = 0;
        public int ratingsCount = 0;
        public boolean mine = false;
        /** v1.1.0: AI 增强检索给出的推荐理由（为空表示未启用或未推荐）。 */
        public String aiNote = "";
        public boolean aiRecommended = false;
        /** v1.1.0: 音乐等资源的补充信息行（专辑 / 流派 / 时长 / 标签等，尽量从来源接口提取）。 */
        public String metaLine = "";
    }

    /** v1.1.0: 发现页高级搜索选项（类型 / 来源 / 授权范围 / AI 增强）。 */
    public static class SearchOptions {
        public String query = "";
        /** all | book | article | audio */
        public String type = "all";
        /** 来源筛选关键词，空 = 全部来源。 */
        public String source = "";
        /** true 时只保留明确开放授权（公版 / CC / CC0 / Openverse 等）的资源。 */
        public boolean openOnly = false;
        /** 使用用户自己配置的 AI API 做查询扩展、筛选与排序（未配置时自动回退基础检索）。 */
        public boolean ai = true;
    }

    public static class Comment {
        public String id = "";
        public String author = "";
        public String text = "";
        public String replyTo = "";
        public int rating = 5;
        public long time = 0L;
        public int likes = 0;
        public boolean liked = false;
        public boolean mine = false;
    }

    public static class CollectionItem {
        public String id = "";
        public String kind = "sentence"; // sentence / chapter / mix
        public String text = "";
        public String bookId = "";
        public String bookTitle = "";
        public int chapter = 0;
        public int seg = 0;
        public String colorKey = "";
        public String album = "默认合集";
        public String recipeMusic = "";
        public int musicVol = 60;
        public String recipeNoise = "rain";
        public int noiseVol = 40;
        public int narrVol = 100;
        public int likes = 0;
        public boolean liked = false;
        public long createdAt = 0L;
    }

    public static class AiTrack {
        public String id = "";
        public String name = "";
        public String prompt = "";
        public String tags = "";
        public String instrument = "钢琴";
        public int bpm = 60;
        public int durationSec = 120;
        public String filePath = "";
        public long createdAt = 0L;
        public boolean inMix = false;
    }

    public interface SearchDone {
        void onDone(List<Resource> list, boolean online, String note);
    }

    // ---------------------------------------------------------------- persistence

    private static synchronized JSONObject data(Context c) {
        if (root != null) {
            return root;
        }
        try {
            File f = new File(c.getApplicationContext().getFilesDir(), "community.json");
            if (f.exists()) {
                String raw = Library.readText(f);
                if (raw != null && raw.trim().length() > 0) {
                    root = new JSONObject(raw);
                }
            }
        } catch (Throwable ignored) {
        }
        if (root == null) {
            root = new JSONObject();
        }
        return root;
    }

    private static synchronized void save(Context c) {
        try {
            File f = new File(c.getApplicationContext().getFilesDir(), "community.json");
            Library.writeText(f, data(c).toString());
        } catch (Throwable ignored) {
        }
    }

    public static synchronized void resetCache() {
        root = null;
    }

    private static JSONArray arr(JSONObject o, String key) {
        JSONArray a = o.optJSONArray(key);
        if (a == null) {
            a = new JSONArray();
            try {
                o.put(key, a);
            } catch (Throwable ignored) {
            }
        }
        return a;
    }

    private static JSONObject obj(JSONObject o, String key) {
        JSONObject x = o.optJSONObject(key);
        if (x == null) {
            x = new JSONObject();
            try {
                o.put(key, x);
            } catch (Throwable ignored) {
            }
        }
        return x;
    }

    private static String s(JSONObject o, String k) {
        return o == null ? "" : o.optString(k, "");
    }

    // ---------------------------------------------------------------- discover catalog & search

    private static Resource offline(String id, String title, String author, String type, String source,
                                    String license, String desc, String url) {
        Resource r = new Resource();
        r.id = id;
        r.title = title;
        r.author = author;
        r.type = type;
        r.source = source;
        r.license = license;
        r.desc = desc;
        r.downloadUrl = url;
        r.rating = 4.6;
        r.ratingsCount = 128;
        if (id != null && id.startsWith("pg-")) {
            String digits = id.substring(3);
            if (digits.matches("[0-9]+")) {
                r.coverUrl = "https://www.gutenberg.org/cache/epub/" + digits + "/pg" + digits + ".cover.medium.jpg";
            }
        }
        return r;
    }

    /**
     * v1.1.0: cover candidates for a discovered resource. The first entry is the source's own cover
     * (when provided); books additionally fall back to the Open Library title cover API.
     */
    public static String[] coverCandidates(Resource r) {
        List<String> out = new ArrayList<>();
        if (r == null) {
            return new String[0];
        }
        String c0 = r.coverUrl == null ? "" : r.coverUrl.trim();
        if (c0.startsWith("http://") || c0.startsWith("https://")) {
            out.add(c0);
        }
        if (!"音频".equals(r.type)) {
            String ol = openLibraryCoverUrl(r.title);
            if (ol.length() > 0 && !out.contains(ol)) {
                out.add(ol);
            }
        }
        return out.toArray(new String[0]);
    }

    /** Open Library cover-by-title URL for a book title ("中文名（English Title）" uses the English part). */
    public static String openLibraryCoverUrl(String title) {
        String t = title == null ? "" : title.trim();
        if (t.length() == 0) {
            return "";
        }
        int l = t.lastIndexOf('（');
        int rp = t.lastIndexOf('）');
        if (l >= 0 && rp > l + 1 && hasCjk(t.substring(0, l))) {
            String inner = t.substring(l + 1, rp).trim();
            if (inner.length() > 0 && !hasCjk(inner)) {
                t = inner;
            }
        }
        // Drop a trailing parenthetical edition note for cleaner matching.
        t = t.replaceAll("\\s*[（(][^（()）]*[)）]\\s*$", "").trim();
        if (t.length() == 0) {
            return "";
        }
        return "https://covers.openlibrary.org/b/title/" + enc(t) + "-M.jpg?default=false";
    }

    /** 中文热搜标签 → 古腾堡目录可命中的英文关键词；用于本地目录匹配与联网检索。 */
    public static String mapQuery(String q) {
        if (q == null) {
            return "";
        }
        String t = q.trim();
        if ("睡前短篇".equals(t)) {
            return "short stories";
        }
        if ("公版名著".equals(t)) {
            return "classic novel";
        }
        if ("童话".equals(t)) {
            return "fairy tales";
        }
        if ("悬疑".equals(t)) {
            return "sherlock holmes";
        }
        if ("诗歌".equals(t)) {
            return "poems";
        }
        if ("英文原版".equals(t)) {
            return "english";
        }
        return t;
    }

    public static List<Resource> curated() {
        List<Resource> list = new ArrayList<>();
        list.add(offline("pg-24264", "红楼梦（Dream of the Red Chamber）", "曹雪芹", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "classic novel · 中国古典四大名著之一，古腾堡计划公开电子文本。", "https://www.gutenberg.org/cache/epub/24264/pg24264.txt"));
        list.add(offline("pg-132", "孙子兵法（The Art of War）", "孙武", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "classic · 英文译本，古腾堡计划公开电子文本。", "https://www.gutenberg.org/cache/epub/132/pg132.txt"));
        list.add(offline("pg-216", "道德经（Tao Te Ching）", "老子", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "classic · 英文译本，古腾堡计划公开电子文本。", "https://www.gutenberg.org/cache/epub/216/pg216.txt"));
        list.add(offline("pg-1345", "傲慢与偏见（Pride and Prejudice）", "简·奥斯汀", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "english classic novel · 英文原版，古腾堡计划公开电子文本。", "https://www.gutenberg.org/cache/epub/1345/pg1345.txt"));
        list.add(offline("pg-11", "爱丽丝梦游仙境（Alice's Adventures in Wonderland）", "刘易斯·卡罗尔", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "fairy tales · english fantasy · 英文原版童话，古腾堡计划公开电子文本。", "https://www.gutenberg.org/cache/epub/11/pg11.txt"));
        list.add(offline("pg-1661", "福尔摩斯探案集（The Adventures of Sherlock Holmes）", "阿瑟·柯南·道尔", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "sherlock holmes · short stories · 英文原版悬疑短篇集。", "https://www.gutenberg.org/cache/epub/1661/pg1661.txt"));
        list.add(offline("pg-2591", "格林童话（Grimm's Fairy Tales）", "格林兄弟", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "fairy tales · short stories · 英文译本童话集。", "https://www.gutenberg.org/cache/epub/2591/pg2591.txt"));
        list.add(offline("pg-205", "瓦尔登湖（Walden）", "亨利·戴维·梭罗", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "english · 自然随笔，古腾堡计划公开电子文本。", "https://www.gutenberg.org/cache/epub/205/pg205.txt"));
        list.add(offline("pg-11339", "伊索寓言（Aesop's Fables）", "伊索", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "fairy tales · short stories · 英文译本寓言集。", "https://www.gutenberg.org/cache/epub/11339/pg11339.txt"));
        list.add(offline("pg-1952", "黄色墙纸（The Yellow Wallpaper）", "夏洛特·珀金斯·吉尔曼", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "short stories · english · 英文短篇，古腾堡计划公开电子文本。", "https://www.gutenberg.org/cache/epub/1952/pg1952.txt"));
        list.add(offline("pg-1322", "草叶集（Leaves of Grass）", "沃尔特·惠特曼", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "poems · english · 英文诗集，古腾堡计划公开电子文本。", "https://www.gutenberg.org/cache/epub/1322/pg1322.txt"));
        list.add(offline("pg-2680", "沉思录（Meditations）", "马可·奥勒留", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "classic · english · 英文译本，古腾堡计划公开电子文本。", "https://www.gutenberg.org/cache/epub/2680/pg2680.txt"));
        list.add(offline("pg-514", "小妇人（Little Women）", "路易莎·梅·奥尔科特", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "classic novel · english · 英文原版小说。", "https://www.gutenberg.org/cache/epub/514/pg514.txt"));
        list.add(offline("pg-120", "金银岛（Treasure Island）", "罗伯特·路易斯·史蒂文森", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "english · 冒险小说英文原版，古腾堡计划公开电子文本。", "https://www.gutenberg.org/cache/epub/120/pg120.txt"));
        list.add(offline("pg-17396", "秘密花园（The Secret Garden）", "弗朗西丝·霍奇森·伯内特", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "english · classic novel · 英文原版小说。", "https://www.gutenberg.org/cache/epub/17396/pg17396.txt"));
        list.add(offline("pg-1065", "乌鸦与诗集（The Raven）", "埃德加·爱伦·坡", "公版书", "古腾堡计划",
                "公版书 · Public Domain", "poems · short stories · english · 英文诗歌与短篇。", "https://www.gutenberg.org/cache/epub/1065/pg1065.txt"));
        return list;
    }

    /** 发现页检索：离线精选公版书 + 多个免费公开来源（书本与音乐，并行请求，互不阻塞）。 */
    public static void search(final Context c, final String query, final SearchDone done) {
        SearchOptions o = new SearchOptions();
        o.query = query == null ? "" : query.trim();
        search(c, o, done);
    }

    /** v1.1.0: 发现页高级搜索 + 可选 AI 增强（用户自己的 API Key，未配置不影响基础 7 来源检索）。 */
    public static void search(final Context c, final SearchOptions options, final SearchDone done) {
        final Handler h = new Handler(Looper.getMainLooper());
        final SearchOptions opts = options == null ? new SearchOptions() : options;
        final String q = opts.query == null ? "" : opts.query.trim();
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<Resource> out = new ArrayList<>();
                // 1) curated offline catalog (always available)
                String mapped = mapQuery(q).toLowerCase(Locale.ROOT);
                String ql = q.toLowerCase(Locale.ROOT);
                List<Resource> base = curated();
                for (Resource r : base) {
                    String hay = (r.title + " " + r.author + " " + r.desc).toLowerCase(Locale.ROOT);
                    boolean hit = q.length() == 0 || hay.contains(ql);
                    if (!hit && mapped.length() > 0) {
                        for (String kw : mapped.split(" ")) {
                            if (kw.length() > 2 && hay.contains(kw)) {
                                hit = true;
                                break;
                            }
                        }
                    }
                    if (hit) {
                        addIfAbsent(out, r);
                    }
                }
                // 2.5) v1.3 内置 CC0 / 公版精选助眠歌单（保底层，打开即播，不依赖外网搜索波动）
                if (q.length() == 0 || "all".equalsIgnoreCase(opts.type) || "audio".equalsIgnoreCase(opts.type)) {
                    String ql2 = q.toLowerCase(Locale.ROOT);
                    String mq = mapQueryMusic(q).toLowerCase(Locale.ROOT);
                    for (Resource r : OnlineMusic.curated(c)) {
                        String hay = (r.title + " " + r.author + " " + r.desc + " " + (r.metaLine == null ? "" : r.metaLine)).toLowerCase(Locale.ROOT);
                        boolean hit = ql2.length() == 0 || hay.contains(ql2);
                        if (!hit) {
                            for (String kw : mq.split("\\s+")) {
                                if (kw.length() > 2 && hay.contains(kw)) {
                                    hit = true;
                                    break;
                                }
                            }
                        }
                        if (hit) {
                            addIfAbsent(out, r);
                        }
                    }
                }
                // 3) online: public sources in parallel (books + compliant full-length music library).
                // v1.3: removed iTunes 30s previews entirely; music comes from Jamendo official API v3
                // (configurable Client ID, CC BY-NC filtered), built-in CC0 playlist and Internet Archive classical.
                final String bookQ = q.length() == 0 ? "classic literature" : mapQuery(q);
                final String zhQ = mapQueryZh(q);
                final String musicQ = mapQueryMusic(q);
                final String sceneTag = sceneTagFor(q);
                final Map<String, String> status = new java.util.concurrent.ConcurrentHashMap<>();
                final List<Resource> guten = Collections.synchronizedList(new ArrayList<Resource>());
                final List<Resource> gutendex = Collections.synchronizedList(new ArrayList<Resource>());
                final List<Resource> wiki = Collections.synchronizedList(new ArrayList<Resource>());
                final List<Resource> jamendo = Collections.synchronizedList(new ArrayList<Resource>());
                final List<Resource> archiveCls = Collections.synchronizedList(new ArrayList<Resource>());
                final List<Resource> openverse = Collections.synchronizedList(new ArrayList<Resource>());
                final List<Resource> commons = Collections.synchronizedList(new ArrayList<Resource>());
                Thread[] workers = new Thread[]{
                        sourceThread("gutenberg", new Runnable() {
                            @Override
                            public void run() {
                                boolean r = searchGutenberg(bookQ, guten);
                                status.put("古腾堡", r ? "✓" + guten.size() : "不可达");
                            }
                        }),
                        sourceThread("gutendex", new Runnable() {
                            @Override
                            public void run() {
                                boolean r = searchGutendex(bookQ, gutendex);
                                status.put("Gutendex镜像", r ? "✓" + gutendex.size() : "不可达");
                            }
                        }),
                        sourceThread("wikisource", new Runnable() {
                            @Override
                            public void run() {
                                boolean r = searchWikisource(zhQ, wiki);
                                status.put("维基文库", r ? "✓" + wiki.size() : "不可达");
                            }
                        }),
                        sourceThread("jamendo", new Runnable() {
                            @Override
                            public void run() {
                                boolean r = OnlineMusic.searchJamendo(c, musicQ, sceneTag, jamendo);
                                boolean hasKey = Prefs.jamendoClientId(c).length() > 0;
                                status.put("Jamendo", r ? "✓" + jamendo.size() : (hasKey ? "不可达" : "未配置 Client ID"));
                            }
                        }),
                        sourceThread("openverse", new Runnable() {
                            @Override
                            public void run() {
                                boolean r = searchOpenverse(musicQ, openverse);
                                status.put("Openverse", r ? "✓" + openverse.size() : "不可达");
                            }
                        }),
                        sourceThread("commons", new Runnable() {
                            @Override
                            public void run() {
                                boolean r = searchCommonsAudio(musicQ, commons);
                                status.put("维基共享", r ? "✓" + commons.size() : "不可达");
                            }
                        }),
                        sourceThread("archive-classical", new Runnable() {
                            @Override
                            public void run() {
                                boolean r = OnlineMusic.searchArchiveClassical(musicQ, archiveCls);
                                status.put("Internet Archive古典", r ? "✓" + archiveCls.size() : "不可达");
                            }
                        })
                };
                for (Thread t : workers) {
                    t.start();
                }
                long deadline = System.currentTimeMillis() + 8500L;
                for (Thread t : workers) {
                    long left = deadline - System.currentTimeMillis();
                    if (left <= 0) {
                        break;
                    }
                    try {
                        t.join(left);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                List<List<Resource>> groups = new ArrayList<>();
                groups.add(guten);
                groups.add(gutendex);
                groups.add(wiki);
                groups.add(jamendo);
                groups.add(archiveCls);
                groups.add(openverse);
                groups.add(commons);
                int okCount = 0;
                for (List<Resource> g : groups) {
                    List<Resource> copy;
                    synchronized (g) {
                        copy = new ArrayList<>(g);
                    }
                    if (!copy.isEmpty()) {
                        okCount++;
                    }
                    for (Resource r : copy) {
                        addIfAbsent(out, r);
                    }
                }
                // Any source without a status finished after the deadline (still running) or threw.
                String[] sourceNames = {"古腾堡", "Gutendex镜像", "维基文库", "Jamendo", "Internet Archive古典", "Openverse", "维基共享"};
                for (String sn : sourceNames) {
                    if (!status.containsKey(sn)) {
                        status.put(sn, "超时");
                    }
                }
                StringBuilder okList = new StringBuilder();
                StringBuilder badList = new StringBuilder();
                boolean anyReachable = false;
                for (String sn : sourceNames) {
                    String st = status.get(sn);
                    boolean good = st != null && st.startsWith("✓");
                    if (good) {
                        anyReachable = true;
                    }
                    if (good && st.length() > 1 && !"✓0".equals(st)) {
                        if (okList.length() > 0) {
                            okList.append("、");
                        }
                        okList.append(sn).append("(").append(st.substring(1)).append(")");
                    } else if (!good) {
                        if (badList.length() > 0) {
                            badList.append("、");
                        }
                        badList.append(sn).append(" ").append(st == null ? "超时" : st);
                    }
                }
                // v1.1.0: apply advanced filters (type / source / open license only).
                List<Resource> filtered = new ArrayList<>();
                int removedByFilter = 0;
                for (Resource r : out) {
                    if (matchesOptions(r, opts)) {
                        filtered.add(r);
                    } else {
                        removedByFilter++;
                    }
                }
                out = filtered;
                Collections.sort(out, new Comparator<Resource>() {
                    @Override
                    public int compare(Resource a, Resource b) {
                        int pa = "音频".equals(a.type) ? 2 : 1;
                        int pb = "音频".equals(b.type) ? 2 : 1;
                        return pa - pb;
                    }
                });
                // v1.1.0: optional AI enhancement using the user's own configured API.
                String aiNote = "";
                LlmClient.LlmConfig llm = Prefs.llm(c);
                if (opts.ai) {
                    if (llm != null && llm.ok()) {
                        try {
                            aiNote = aiEnhance(llm, q, opts, out);
                        } catch (Throwable t) {
                            String m = t.getMessage() == null ? t.toString() : t.getMessage();
                            if (m.length() > 70) {
                                m = m.substring(0, 70) + "…";
                            }
                            aiNote = "AI 增强未完成（" + m + "），已显示基础检索结果";
                        }
                    } else {
                        aiNote = "未配置 AI API，仅使用基础检索；可在「我的 → 高级与开发者」配置后启用 AI 增强";
                    }
                }
                boolean online = anyReachable || okCount > 0;
                StringBuilder noteB = new StringBuilder();
                if (online) {
                    noteB.append("已联网检索 7 个免费公开来源");
                    if (okList.length() > 0) {
                        noteB.append("，成功：").append(okList);
                    }
                    if (badList.length() > 0) {
                        noteB.append("；部分来源不可达：").append(badList);
                    }
                    noteB.append(" · 找到 ").append(out.size()).append(" 条结果");
                } else {
                    // Some networks return an empty body / slow handshake; still show curated books offline.
                    noteB.append("当前无法联网检索，展示本地目录与离线公版书推荐 · ").append(out.size()).append(" 条结果");
                    if (badList.length() > 0) {
                        noteB.append("（来源状态：").append(badList).append("）");
                    }
                }
                if (removedByFilter > 0) {
                    noteB.append(" · 已按高级筛选隐藏 ").append(removedByFilter).append(" 条");
                }
                if (aiNote != null && aiNote.length() > 0) {
                    noteB.append(" · ").append(aiNote);
                }
                String note = noteB.toString();
                final List<Resource> fin = out;
                final boolean on = online;
                final String fnote = note;
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (done != null) {
                            done.onDone(fin, on, fnote);
                        }
                    }
                });
            }
        }, "nomi-discover").start();
    }

    /**
     * v1.1.0: 资源是否带有可识别的开放授权标注（公版 / Public Domain / CC / CC0 / 开放授权）。
     * 未标注或仅写「免费」「试听」「以来源页为准」的一律视为未核实授权。
     */
    public static boolean isOpenLicense(Resource r) {
        if (r == null) {
            return false;
        }
        String l = (r.license == null ? "" : r.license).toLowerCase(Locale.ROOT);
        if (l.length() == 0) {
            return false;
        }
        if (l.contains("公版") || l.contains("public domain") || l.contains("cc0")) {
            return true;
        }
        if (l.contains("cc by") || l.contains("cc-by") || l.contains("cc by-sa") || l.contains("cc-by-sa")) {
            return true;
        }
        if (l.contains("creative commons") || l.contains("开放授权") || l.contains("open license")) {
            return true;
        }
        // generic "CC ..." license strings such as "CC BY 4.0", "CC BY-NC 2.0"
        return l.matches(".*\\bcc[\\s-]+(by|zero).*");
    }

    /** v1.1.0: 高级搜索筛选（类型 / 来源 / 仅开放授权）。 */
    static boolean matchesOptions(Resource r, SearchOptions o) {
        if (r == null) {
            return false;
        }
        if (o != null) {
            String type = o.type == null ? "all" : o.type.trim().toLowerCase(Locale.ROOT);
            if (type.length() > 0 && !"all".equals(type)) {
                if ("book".equals(type) || "公版书".equals(type)) {
                    if (!"公版书".equals(r.type)) {
                        return false;
                    }
                } else if ("article".equals(type) || "网页文章".equals(type)) {
                    if (!"网页文章".equals(r.type)) {
                        return false;
                    }
                } else if ("audio".equals(type) || "音频".equals(type)) {
                    if (!"音频".equals(r.type)) {
                        return false;
                    }
                } else {
                    return false;
                }
            }
            if (o.source != null && o.source.trim().length() > 0) {
                String want = o.source.trim().toLowerCase(Locale.ROOT);
                String hay = (r.source == null ? "" : r.source).toLowerCase(Locale.ROOT);
                String id = r.id == null ? "" : r.id;
                String aliases = hay;
                if (id.startsWith("pg-")) {
                    aliases += " gutenberg 古腾堡 gutendex";
                } else if (id.startsWith("wsbook-")) {
                    aliases += " wikisource 维基文库";
                } else if (id.startsWith("ov-")) {
                    aliases += " openverse";
                } else if (id.startsWith("wc-")) {
                    aliases += " wikimedia commons 维基共享";
                } else if (id.startsWith("jm-")) {
                    aliases += " jamendo 在线曲库 独立音乐";
                } else if (id.startsWith("om-")) {
                    aliases += " onlinemusic 内置 cc0 精选 助眠 钢琴 古典 雨声 白噪音";
                } else if (id.startsWith("ia-")) {
                    aliases += " archive internet archive 古典 公版 musopen";
                }
                if (!aliases.contains(want)) {
                    return false;
                }
            }
            if (o.openOnly && !isOpenLicense(r)) {
                return false;
            }
        }
        return true;
    }

    /** v1.1.0: 导入 / 加入资产前的授权与用途确认文案（供发现页与资源详情页共用）。 */
    public static String importConfirmText(Resource r) {
        if (r == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("资源：").append(r.title == null ? "" : r.title).append("\n");
        if (r.author != null && r.author.trim().length() > 0) {
            sb.append("作者 / 上传者（署名）：").append(r.author.trim()).append("\n");
        }
        if (r.id != null && r.id.startsWith("jm-")) {
            sb.append("许可要求：Jamendo 独立音乐使用 CC 协议（CC BY / CC BY-SA 等），使用时必须保留作者署名、许可名称与来源链接，不得删除权利声明；CC BY-NC 非商用曲目已在检索阶段自动过滤。\n");
        }
        sb.append("类型：").append(r.type == null ? "" : r.type).append("\n");
        sb.append("来源：").append(r.source == null || r.source.length() == 0 ? "未标注" : r.source).append("\n");
        sb.append("授权标注：").append(r.license == null || r.license.trim().length() == 0 ? "未标注" : r.license.trim()).append("\n\n");
        if (isOpenLicense(r)) {
            sb.append("该资源标注为开放授权 / 公版；仍请你核对授权范围（如署名、非商业性使用、相同方式共享等要求）后再使用。\n\n");
        } else {
            sb.append("⚠ 该资源未标注明确开放授权（可能仅为试听片段、以来源页授权为准或授权不明），可能受著作权保护。\n")
                    .append("请仅在你已获得合法授权，或属于法律允许的合理使用范围时加入与使用；否则请勿下载、复制或传播。\n\n");
        }
        sb.append("用途与责任：加入后仅保存在本机，供你个人阅读 / 收听；本应用不拥有、不审核、不背书该内容，下载与使用产生的版权等责任由你自行承担。");
        return sb.toString();
    }

    /**
     * v1.1.0: AI 增强执行。使用用户自己配置的模型做两件事：
     * 1) 当基础检索结果较少时，让模型扩展检索关键词并补充调用公开来源；
     * 2) 对候选列表做保守的筛选与排序，写入 aiRecommended / aiNote（只允许从候选里选，不编造资源）。
     */
    private static String aiEnhance(LlmClient.LlmConfig llm, String q, SearchOptions opts, List<Resource> out) throws Exception {
        int expanded = 0;
        if (q != null && q.trim().length() > 0 && out.size() < 6) {
            List<String> kws = aiKeywords(llm, q.trim(), opts);
            for (String kw : kws) {
                if (kw == null || kw.trim().length() == 0 || kw.trim().equalsIgnoreCase(q.trim())) {
                    continue;
                }
                final String k = kw.trim();
                final List<Resource> extra = Collections.synchronizedList(new ArrayList<Resource>());
                Thread[] ts = new Thread[]{
                        sourceThread("ai-gutendex", new Runnable() {
                            @Override
                            public void run() {
                                searchGutendex(k, extra);
                            }
                        }),
                        sourceThread("ai-openverse", new Runnable() {
                            @Override
                            public void run() {
                                searchOpenverse(k, extra);
                            }
                        }),
                        sourceThread("ai-archive", new Runnable() {
                            @Override
                            public void run() {
                                searchArchiveAudio(k, extra);
                            }
                        }),
                        sourceThread("ai-gutenberg", new Runnable() {
                            @Override
                            public void run() {
                                searchGutenberg(k, extra);
                            }
                        })
                };
                for (Thread t : ts) {
                    t.start();
                }
                long deadline = System.currentTimeMillis() + 6500L;
                for (Thread t : ts) {
                    long left = deadline - System.currentTimeMillis();
                    if (left <= 0) {
                        break;
                    }
                    try {
                        t.join(left);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                int added = 0;
                synchronized (extra) {
                    for (Resource r : new ArrayList<>(extra)) {
                        if (r == null || !matchesOptions(r, opts)) {
                            continue;
                        }
                        boolean dup = false;
                        for (Resource x : out) {
                            if ((x.id != null && x.id.equals(r.id)) || (x.title != null && x.title.equals(r.title))) {
                                dup = true;
                                break;
                            }
                        }
                        if (dup || added >= 6) {
                            continue;
                        }
                        r.aiNote = "AI 扩展关键词「" + clip(k, 30) + "」检索到";
                        out.add(r);
                        added++;
                        expanded++;
                    }
                }
            }
        }
        int recommended = out.isEmpty() ? 0 : aiRank(llm, q == null ? "" : q.trim(), out);
        StringBuilder note = new StringBuilder();
        if (recommended > 0) {
            note.append("AI 已推荐 ").append(recommended).append(" 条");
        } else {
            note.append("AI 已分析，未找到更匹配的资源（保留基础结果）");
        }
        if (expanded > 0) {
            note.append("，并用 AI 扩展关键词补充 ").append(expanded).append(" 条");
        }
        return note.toString();
    }

    /** Ask the configured model for up to 3 search keywords (English first for the public sources). */
    private static List<String> aiKeywords(LlmClient.LlmConfig llm, String q, SearchOptions opts) throws Exception {
        String sys = "你是电子书与音乐资源的检索助手。用户想找合法、免费或开放授权的阅读 / 音频资源。"
                + "请把用户需求改写成最多 2 条检索关键词：优先给出适合 Gutenberg、Gutendex、Openverse、Internet Archive 等英文数据库的英文关键词（每条不超过 5 个英文单词），"
                + "可附 1 条中文关键词。只输出一个 JSON 字符串数组，例如 [\"sleep piano\",\"bedtime story\"]，不要解释，不要输出其他内容。";
        StringBuilder u = new StringBuilder("用户需求：").append(q);
        if (opts != null) {
            if (opts.type != null && !"all".equals(opts.type)) {
                u.append("\n期望类型：").append(opts.type);
            }
            if (opts.source != null && opts.source.trim().length() > 0) {
                u.append("\n偏好来源：").append(opts.source.trim());
            }
            if (opts.openOnly) {
                u.append("\n只接受开放授权 / 公版资源");
            }
        }
        String reply = LlmClient.chat(llm, sys, u.toString(), 220, 0.2);
        List<String> out = new ArrayList<>();
        String json = extractJsonArray(reply);
        if (json != null) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length() && out.size() < 2; i++) {
                    String k = arr.optString(i, "").trim();
                    if (k.length() > 0 && k.length() <= 60) {
                        out.add(k);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (out.isEmpty() && reply != null) {
            for (String line : reply.split("[\\r\\n]+")) {
                String k = line.replaceAll("^[\\s\\-•*\\d\\.\\)、]+", "").replace("\"", "").replace("`", "").trim();
                if (k.length() > 0 && k.length() <= 60 && !k.startsWith("[") && !k.startsWith("]") && out.size() < 2) {
                    out.add(k);
                }
            }
        }
        return out;
    }

    /**
     * Ask the model to pick and order the best matches from the candidate list only.
     * Returns the number of recommended items; recommended items are moved to the front.
     */
    private static int aiRank(LlmClient.LlmConfig llm, String q, List<Resource> out) throws Exception {
        int n = Math.min(out.size(), 30);
        StringBuilder cand = new StringBuilder();
        for (int i = 0; i < n; i++) {
            Resource r = out.get(i);
            cand.append("[").append(i).append("] ")
                    .append(clip(r.title, 60)).append(" | ")
                    .append(clip(r.author, 30)).append(" | ")
                    .append(r.type).append(" | ")
                    .append(clip(r.source, 40)).append(" | ")
                    .append(clip(r.license, 40)).append("\n");
        }
        String sys = "你是严格、保守的资源筛选助手。只能从用户提供的候选列表中选择，禁止编造列表之外的资源，禁止输出下载链接。"
                + "目标：根据用户需求，只挑选主题确实匹配、且授权清晰（公版、CC、开放授权）或明确标注为合法免费的条目，最多 8 条；"
                + "不相关、主题牵强、授权不明且来源不可靠的条目不要选；若没有合适条目，返回 []。"
                + "只输出 JSON 数组，每项形如 {\"index\":数字,\"reason\":\"不超过 25 字的中文推荐理由\"}，按推荐优先级从高到低排序，不要输出其他内容。";
        String need = q.length() == 0 ? "（未填写关键词，请按高质量、授权清晰的资源推荐）" : q;
        String reply = LlmClient.chat(llm, sys, "用户需求：" + need + "\n\n候选列表：\n" + cand, 700, 0.1);
        String json = extractJsonArray(reply);
        if (json == null) {
            return 0;
        }
        JSONArray arr;
        try {
            arr = new JSONArray(json);
        } catch (Throwable t) {
            return 0;
        }
        java.util.LinkedHashMap<Integer, String> picked = new java.util.LinkedHashMap<>();
        Set<Integer> used = new HashSet<>();
        for (int i = 0; i < arr.length() && picked.size() < 8; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            int idx = o.optInt("index", -1);
            if (idx < 0 || idx >= n || used.contains(idx)) {
                continue;
            }
            String reason = clip(o.optString("reason", "").trim(), 40);
            Resource r = out.get(idx);
            // Never let the model claim an authorization the resource itself does not carry.
            if ((reason.contains("公版") || reason.contains("公共领域") || reason.toLowerCase(Locale.ROOT).contains("open"))
                    && !isOpenLicense(r)) {
                reason = "主题匹配（授权请以来源页为准）";
            }
            picked.put(idx, reason);
            used.add(idx);
        }
        if (picked.isEmpty()) {
            return 0;
        }
        List<Resource> reordered = new ArrayList<>();
        for (Map.Entry<Integer, String> en : picked.entrySet()) {
            Resource r = out.get(en.getKey());
            r.aiRecommended = true;
            r.aiNote = en.getValue().length() == 0 ? "AI 推荐" : en.getValue();
            reordered.add(r);
        }
        for (int i = 0; i < out.size(); i++) {
            if (!used.contains(i)) {
                reordered.add(out.get(i));
            }
        }
        out.clear();
        out.addAll(reordered);
        return picked.size();
    }

    private static String extractJsonArray(String s) {
        if (s == null) {
            return null;
        }
        int a = s.indexOf('[');
        int b = s.lastIndexOf(']');
        if (a < 0 || b <= a) {
            return null;
        }
        return s.substring(a, b + 1);
    }

    private static Thread sourceThread(String name, final Runnable body) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    body.run();
                } catch (Throwable ignored) {
                }
            }
        }, "nomi-src-" + name);
        t.setDaemon(true);
        return t;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8").replace("+", "%20");
        } catch (Throwable t) {
            return "";
        }
    }

    private static String stripHtml(String s) {
        if (s == null) {
            return "";
        }
        String t = s.replaceAll("(?s)<[^>]*>", " ");
        t = t.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ");
        return t.replaceAll("\\s+", " ").trim();
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    private static String fmtAudioDuration(int seconds) {
        int s = Math.max(0, seconds);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private static boolean hasCjk(String s) {
        if (s == null) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) {
                return true;
            }
        }
        return false;
    }

    /** 中文热搜标签 / 英文关键词 → 维基文库可命中的中文关键词。 */
    public static String mapQueryZh(String q) {
        String t = q == null ? "" : q.trim();
        if (t.length() == 0) {
            return "经典";
        }
        if ("睡前短篇".equals(t)) {
            return "故事";
        }
        if ("公版名著".equals(t)) {
            return "名著";
        }
        if ("童话".equals(t)) {
            return "童话";
        }
        if ("悬疑".equals(t)) {
            return "侦探";
        }
        if ("诗歌".equals(t)) {
            return "诗";
        }
        if ("英文原版".equals(t)) {
            return "English";
        }
        if (hasCjk(t)) {
            return t;
        }
        String l = t.toLowerCase(Locale.ROOT);
        if (l.contains("short stories") || l.contains("story")) {
            return "故事";
        }
        if (l.contains("classic")) {
            return "名著";
        }
        if (l.contains("fairy")) {
            return "童话";
        }
        if (l.contains("sherlock") || l.contains("mystery")) {
            return "侦探";
        }
        if (l.contains("poem") || l.contains("poetry")) {
            return "诗";
        }
        if (l.contains("english")) {
            return "English";
        }
        return t;
    }

    /** 中文关键词 / 热搜标签 → 音乐来源（Openverse / 维基共享资源）可命中的关键词。 */
    /** v1.3: 场景分类关键词 → Jamendo fuzzytags（空表示用搜索词）。 */
    public static String sceneTagFor(String q) {
        String t = q == null ? "" : q.trim();
        if (t.length() == 0) {
            return "";
        }
        if (t.contains("\u94a2\u7434") || t.toLowerCase(Locale.ROOT).contains("piano")) {
            return "piano";
        }
        if (t.contains("\u53e4\u5178") || t.toLowerCase(Locale.ROOT).contains("classical")) {
            return "classical";
        }
        if (t.toLowerCase(Locale.ROOT).contains("lofi") || t.toLowerCase(Locale.ROOT).contains("lo-fi") || t.contains("\u4f34\u8bfb")) {
            return "lofi";
        }
        if (t.contains("\u767d\u566a") || t.contains("\u96e8") || t.toLowerCase(Locale.ROOT).contains("rain")) {
            return "relaxing";
        }
        if (t.contains("\u52a9\u7720") || t.contains("\u7761") || t.toLowerCase(Locale.ROOT).contains("sleep")) {
            return "sleep";
        }
        return "";
    }

    public static String mapQueryMusic(String q) {
        String t = q == null ? "" : q.trim();
        if (t.length() == 0) {
            return "classical music";
        }
        if ("睡前短篇".equals(t)) {
            return "sleep piano";
        }
        if ("公版名著".equals(t)) {
            return "classical";
        }
        if ("童话".equals(t)) {
            return "fairytale music";
        }
        if ("悬疑".equals(t)) {
            return "mystery ambient";
        }
        if ("诗歌".equals(t)) {
            return "poetry piano";
        }
        if ("英文原版".equals(t)) {
            return "classical";
        }
        if (t.contains("古典")) {
            return "classical";
        }
        if (t.contains("钢琴")) {
            return "piano";
        }
        if (t.contains("轻音乐")) {
            return "relaxing instrumental";
        }
        if (t.contains("助眠") || t.contains("睡眠") || t.contains("哄睡")) {
            return "sleep";
        }
        if (t.toLowerCase(Locale.ROOT).contains("lo-fi") || t.toLowerCase(Locale.ROOT).contains("lofi") || t.contains("伴读")) {
            return "lofi";
        }
        if (t.contains("白噪")) {
            return "rain";
        }
        if (t.contains("吉他")) {
            return "guitar";
        }
        if (t.contains("爵士")) {
            return "jazz";
        }
        if (t.contains("自然") || t.contains("雨")) {
            return "nature rain";
        }
        if (t.contains("纯音乐") || t.contains("器乐")) {
            return "instrumental";
        }
        return t;
    }

    // ---- source 1: Project Gutenberg OPDS search (direct gutenberg.org, reliable plain-text URL)
    private static boolean searchGutenberg(String q, List<Resource> out) {
        String body = httpGet("https://www.gutenberg.org/ebooks/search.opds/?query=" + enc(q), 6000);
        if (body == null) {
            return false;
        }
        try {
            int from = 0;
            int added = 0;
            while (added < 10) {
                int s = body.indexOf("<entry", from);
                if (s < 0) {
                    break;
                }
                int e = body.indexOf("</entry>", s);
                if (e < 0) {
                    break;
                }
                String entry = body.substring(s, e);
                from = e + 8;
                String idTag = xmlTag(entry, "id");
                int slash = idTag.lastIndexOf("/ebooks/");
                if (slash < 0) {
                    continue;
                }
                String digits = idTag.substring(slash + 8).replaceAll("[^0-9].*$", "");
                if (digits.length() == 0) {
                    continue;
                }
                String title = xmlTag(entry, "title");
                if (title.length() == 0) {
                    title = "未命名";
                }
                String author = "";
                int a0 = entry.indexOf("<author");
                int a1 = entry.indexOf("</author>", Math.max(0, a0));
                if (a0 >= 0 && a1 > a0) {
                    author = xmlTag(entry.substring(a0, a1), "name");
                }
                String lang = xmlTag(entry, "language");
                String summary = xmlTag(entry, "summary");
                Resource r = new Resource();
                r.id = "pg-" + digits;
                r.title = title;
                r.author = author;
                r.type = "公版书";
                r.source = "古腾堡计划 · gutenberg.org";
                r.license = "公版书 · Public Domain";
                r.desc = "古腾堡计划公开电子文本" + (lang.length() > 0 ? " · " + lang : "")
                        + (summary.length() > 0 ? " · " + clip(summary, 70) : "");
                // Plain UTF-8 text is served at this canonical cache path for every Gutenberg ebook id.
                r.downloadUrl = "https://www.gutenberg.org/cache/epub/" + digits + "/pg" + digits + ".txt";
                r.coverUrl = "https://www.gutenberg.org/cache/epub/" + digits + "/pg" + digits + ".cover.medium.jpg";
                out.add(r);
                added++;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String xmlTag(String xml, String tag) {
        if (xml == null || tag == null) {
            return "";
        }
        try {
            Pattern p = Pattern.compile("<" + tag + "(?:\\s[^>]*)?>(.*?)</" + tag + ">", Pattern.DOTALL);
            Matcher m = p.matcher(xml);
            if (!m.find()) {
                return "";
            }
            String v = m.group(1);
            int c0 = v.indexOf("<![CDATA[");
            if (c0 >= 0) {
                int c1 = v.indexOf("]]>", c0);
                if (c1 > c0) {
                    v = v.substring(c0 + 9, c1);
                }
            }
            v = decodeXml(v);
            return v.replaceAll("\\s+", " ").trim();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String decodeXml(String v) {
        if (v == null) {
            return "";
        }
        String t = v.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
        try {
            Matcher m = Pattern.compile("&#(x?)([0-9a-fA-F]+);").matcher(t);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                int cp;
                if ("x".equals(m.group(1))) {
                    cp = Integer.parseInt(m.group(2), 16);
                } else {
                    cp = Integer.parseInt(m.group(2));
                }
                m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(cp))));
            }
            m.appendTail(sb);
            return sb.toString();
        } catch (Throwable t2) {
            return t;
        }
    }

    // ---- source 2: Chinese Wikisource (whole-book aggregation over subpages)
    private static boolean searchWikisource(String q, List<Resource> out) {
        String url = "https://zh.wikisource.org/w/api.php?action=query&list=search&srnamespace=0"
                + "&srlimit=10&format=json&utf8=1&srprop=snippet%7Csize&srsearch=" + enc(q);
        String body = httpGet(url, 5000);
        if (body == null) {
            return false;
        }
        try {
            JSONObject json = new JSONObject(body);
            JSONObject qo = json.optJSONObject("query");
            JSONArray arr = qo == null ? null : qo.optJSONArray("search");
            if (arr == null) {
                return true;
            }
            Set<String> seenRoots = new HashSet<>();
            int added = 0;
            for (int i = 0; i < arr.length() && added < 8; i++) {
                JSONObject s = arr.optJSONObject(i);
                if (s == null) {
                    continue;
                }
                String pageTitle = s.optString("title", "").trim();
                if (pageTitle.length() == 0) {
                    continue;
                }
                // "三國演義/第001回" → root "三國演義": one result aggregates all chapters/subpages
                int slash = pageTitle.indexOf('/');
                String root = slash > 0 ? pageTitle.substring(0, slash) : pageTitle;
                if (root.length() == 0 || !seenRoots.add(root)) {
                    continue;
                }
                Resource r = new Resource();
                r.id = "wsbook-" + Integer.toHexString(root.hashCode());
                r.title = root;
                r.author = "维基文库";
                r.type = "公版书";
                r.source = "维基文库 · 中文全书";
                r.license = "公版 / CC BY-SA · 免费";
                String snippet = stripHtml(s.optString("snippet", ""));
                int size = s.optInt("size", 0);
                r.desc = "维基文库公开中文全书（自动合并章节子页面）"
                        + (snippet.length() > 0 ? " · " + clip(snippet, 60) : "")
                        + (size > 0 ? " · 约 " + Math.max(1, size / 1000) + " 千字符/页" : "");
                r.downloadUrl = "wikisource-book:" + root;
                out.add(r);
                added++;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Fetch the plain-text extract of one Wikisource page (blocking). */
    private static String fetchWikisourceExtract(String title, int timeoutMs) {
        String url = "https://zh.wikisource.org/w/api.php?action=query&prop=extracts&explaintext=1&redirects=1"
                + "&format=json&utf8=1&titles=" + enc(title);
        String body = httpGet(url, timeoutMs);
        if (body == null) {
            return null;
        }
        try {
            JSONObject j = new JSONObject(body);
            JSONObject q = j.optJSONObject("query");
            JSONObject pages = q == null ? null : q.optJSONObject("pages");
            if (pages == null) {
                return null;
            }
            Iterator<String> it = pages.keys();
            while (it.hasNext()) {
                JSONObject pg = pages.optJSONObject(it.next());
                if (pg == null || pg.has("missing")) {
                    continue;
                }
                String ex = pg.optString("extract", "");
                if (ex != null && ex.trim().length() > 0) {
                    return ex;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * Fetch a whole Wikisource book: list subpages ("三國演義/第001回" ...) and fetch their plain-text
     * extracts in batches (exlimit=max, 20 pages per request), then concatenate in page order.
     */
    private static String fetchWikisourceBook(String root, int timeoutMs) {
        if (root == null || root.trim().length() == 0) {
            return null;
        }
        List<String> titles = new ArrayList<>();
        try {
            String u = "https://zh.wikisource.org/w/api.php?action=query&list=allpages&apnamespace=0&aplimit=500"
                    + "&format=json&utf8=1&apprefix=" + enc(root + "/");
            String body = httpGet(u, Math.min(timeoutMs, 9000));
            if (body != null) {
                JSONObject j = new JSONObject(body);
                JSONObject q = j.optJSONObject("query");
                JSONArray arr = q == null ? null : q.optJSONArray("allpages");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject pg = arr.optJSONObject(i);
                        if (pg == null) {
                            continue;
                        }
                        String t = pg.optString("title", "").trim();
                        if (t.length() > 0) {
                            titles.add(t);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (titles.isEmpty()) {
            return fetchWikisourceExtract(root, timeoutMs);
        }
        Collections.sort(titles);
        StringBuilder sb = new StringBuilder();
        final int batch = 20;
        for (int i = 0; i < titles.size() && sb.length() < 1800000; i += batch) {
            List<String> sub = titles.subList(i, Math.min(titles.size(), i + batch));
            StringBuilder tb = new StringBuilder();
            for (int k = 0; k < sub.size(); k++) {
                if (k > 0) {
                    tb.append("%7C");
                }
                tb.append(enc(sub.get(k)));
            }
            String url = "https://zh.wikisource.org/w/api.php?action=query&prop=extracts&explaintext=1&redirects=1"
                    + "&exlimit=max&format=json&utf8=1&titles=" + tb;
            String body = httpGet(url, timeoutMs);
            if (body == null) {
                continue;
            }
            try {
                JSONObject j = new JSONObject(body);
                JSONObject q = j.optJSONObject("query");
                JSONObject pages = q == null ? null : q.optJSONObject("pages");
                if (pages == null) {
                    continue;
                }
                Map<String, String> map = new HashMap<>();
                Iterator<String> it = pages.keys();
                while (it.hasNext()) {
                    JSONObject pg = pages.optJSONObject(it.next());
                    if (pg == null || pg.has("missing")) {
                        continue;
                    }
                    String t = pg.optString("title", "");
                    String ex = pg.optString("extract", "");
                    if (t.length() > 0 && ex != null && ex.trim().length() > 0) {
                        map.put(t, ex.trim());
                    }
                }
                for (String t : sub) {
                    String ex = map.get(t);
                    if (ex == null && sub.size() == 1 && map.size() == 1) {
                        ex = map.values().iterator().next();
                    }
                    if (ex == null || ex.length() == 0) {
                        continue;
                    }
                    if (sb.length() > 0) {
                        sb.append("\n\n");
                    }
                    sb.append(t).append("\n\n").append(ex);
                }
            } catch (Throwable ignored) {
            }
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    // ---- source 4: Openverse audio (Creative Commons / public-domain music aggregator)
    private static boolean searchOpenverse(String q, List<Resource> out) {
        String body = httpGet("https://api.openverse.org/v1/audio/?page_size=10&q=" + enc(q), 5000);
        if (body == null) {
            return false;
        }
        try {
            JSONObject json = new JSONObject(body);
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
                String fileUrl = o.optString("url", "").trim();
                if (fileUrl.length() == 0 || !(fileUrl.startsWith("http://") || fileUrl.startsWith("https://"))) {
                    continue;
                }
                long fsize = o.optLong("filesize", 0L);
                if (fsize > 45L * 1024L * 1024L) {
                    continue;
                }
                String title = o.optString("title", "").trim();
                if (title.length() == 0) {
                    title = "免费音乐";
                }
                Resource r = new Resource();
                r.id = "ov-" + o.optString("id", String.valueOf(i));
                r.title = title;
                r.author = o.optString("creator", "");
                r.type = "音频";
                String prov = o.optString("provider", "");
                if (prov.length() == 0) {
                    prov = o.optString("source", "");
                }
                r.source = "Openverse" + (prov.length() > 0 ? " · " + prov : "");
                String lic = o.optString("license", "");
                String ver = o.optString("license_version", "");
                r.license = (lic.length() > 0 ? "CC " + lic.toUpperCase(Locale.ROOT) + (ver.length() > 0 ? " " + ver : "") + " · 免费开放授权" : "免费开放授权");
                long durRaw = o.optLong("duration", 0L);
                int durSec = durRaw > 10000L ? (int) (durRaw / 1000L) : (int) durRaw;
                StringBuilder tags = new StringBuilder();
                JSONArray tagArr = o.optJSONArray("tags");
                if (tagArr != null) {
                    for (int k = 0; k < tagArr.length() && tags.length() < 40; k++) {
                        JSONObject tg = tagArr.optJSONObject(k);
                        String tn = tg == null ? "" : tg.optString("name", "").trim();
                        if (tn.length() == 0) {
                            continue;
                        }
                        if (tags.length() > 0) {
                            tags.append(" / ");
                        }
                        tags.append(tn);
                    }
                }
                String thumb = o.optString("thumbnail", "").trim();
                if (thumb.startsWith("http://") || thumb.startsWith("https://")) {
                    r.coverUrl = thumb;
                }
                String meta = "";
                if (durSec > 0) {
                    meta += "时长 " + fmtAudioDuration(durSec);
                }
                if (tags.length() > 0) {
                    meta += (meta.length() > 0 ? " · " : "") + "标签 " + tags;
                }
                r.metaLine = meta;
                r.desc = "免费开放授权音乐" + (durSec > 0 ? " · 时长 " + fmtAudioDuration(durSec) : "")
                        + (tags.length() > 0 ? " · 标签 " + tags : "")
                        + "，加入音频资产后可在音乐页 / 混音中播放。";
                r.downloadUrl = fileUrl;
                r.previewUrl = o.optString("foreign_landing_url", "");
                out.add(r);
                added++;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- source 5: Wikimedia Commons audio files
    private static boolean searchCommonsAudio(String q, List<Resource> out) {
        String url = "https://commons.wikimedia.org/w/api.php?action=query&generator=search&gsrnamespace=6&gsrlimit=8"
                + "&prop=imageinfo&iiprop=url%7Csize%7Cmime%7Cextmetadata&iiurlwidth=300&format=json&utf8=1&gsrsearch=" + enc(q + " filetype:audio");
        String body = httpGet(url, 5000);
        if (body == null) {
            return false;
        }
        try {
            JSONObject json = new JSONObject(body);
            JSONObject qo = json.optJSONObject("query");
            JSONObject pages = qo == null ? null : qo.optJSONObject("pages");
            if (pages == null) {
                return true;
            }
            int added = 0;
            Iterator<String> it = pages.keys();
            while (it.hasNext() && added < 8) {
                JSONObject pg = pages.optJSONObject(it.next());
                if (pg == null) {
                    continue;
                }
                JSONArray infos = pg.optJSONArray("imageinfo");
                if (infos == null || infos.length() == 0) {
                    continue;
                }
                JSONObject info = infos.optJSONObject(0);
                if (info == null) {
                    continue;
                }
                String mime = info.optString("mime", "");
                String fileUrl = info.optString("url", "").trim();
                long size = info.optLong("size", 0L);
                if (fileUrl.length() == 0 || !mime.startsWith("audio/") || size > 45L * 1024L * 1024L) {
                    continue;
                }
                String title = pg.optString("title", "免费音乐");
                if (title.startsWith("File:")) {
                    title = title.substring(5);
                }
                int dot = title.lastIndexOf('.');
                if (dot > 0) {
                    title = title.substring(0, dot);
                }
                title = title.replace('_', ' ').trim();
                if (title.length() == 0) {
                    title = "免费音乐";
                }
                Resource r = new Resource();
                r.id = "wc-" + pg.optLong("pageid", Math.abs(title.hashCode()));
                r.title = title;
                String author = "";
                String license = "";
                String desc = "";
                JSONObject ext = info.optJSONObject("extmetadata");
                if (ext != null) {
                    author = stripHtml(optExt(ext, "Artist"));
                    license = stripHtml(optExt(ext, "LicenseShortName"));
                    desc = stripHtml(optExt(ext, "ImageDescription"));
                }
                r.author = clip(author, 40);
                r.type = "音频";
                r.source = "维基共享资源 · Wikimedia Commons";
                r.license = (license.length() > 0 ? license + " · " : "") + "免费音频";
                int durSec = 0;
                try {
                    String dur = optExt(ext, "Duration");
                    if (dur.length() > 0) {
                        durSec = (int) Math.round(Double.parseDouble(dur));
                    }
                } catch (Throwable ignored) {
                }
                String thumb = info.optString("thumburl", "").trim();
                if (thumb.startsWith("http://") || thumb.startsWith("https://")) {
                    r.coverUrl = thumb;
                }
                String album = "";
                if (ext != null) {
                    album = stripHtml(optExt(ext, "Album"));
                }
                String meta = "";
                if (album.length() > 0) {
                    meta += "专辑《" + clip(album, 30) + "》";
                }
                if (durSec > 0) {
                    meta += (meta.length() > 0 ? " · " : "") + "时长 " + fmtAudioDuration(durSec);
                }
                r.metaLine = meta;
                r.desc = (desc.length() > 0 ? clip(desc, 70) + " · " : "维基共享资源免费音频")
                        + (durSec > 0 ? "时长 " + fmtAudioDuration(durSec) + " · " : "")
                        + "加入音频资产后可在音乐页 / 混音中播放。";
                r.downloadUrl = fileUrl;
                r.previewUrl = info.optString("descriptionurl", "");
                out.add(r);
                added++;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- source 6: Gutendex (JSON mirror of Project Gutenberg; reachable when gutenberg.org is blocked)
    private static boolean searchGutendex(String q, List<Resource> out) {
        String body = httpGet("https://gutendex.com/books/?search=" + enc(q), 6000);
        if (body == null) {
            return false;
        }
        try {
            JSONObject json = new JSONObject(body);
            JSONArray results = json.optJSONArray("results");
            if (results == null) {
                return true;
            }
            int added = 0;
            for (int i = 0; i < results.length() && added < 10; i++) {
                JSONObject o = results.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String id = o.optString("id", "").trim();
                if (id.length() == 0) {
                    continue;
                }
                String title = o.optString("title", "").trim();
                if (title.length() == 0) {
                    title = "未命名";
                }
                StringBuilder authors = new StringBuilder();
                JSONArray as = o.optJSONArray("authors");
                if (as != null) {
                    for (int k = 0; k < as.length() && authors.length() < 60; k++) {
                        JSONObject a = as.optJSONObject(k);
                        if (a == null) {
                            continue;
                        }
                        String nm = a.optString("name", "").trim();
                        if (nm.length() == 0) {
                            continue;
                        }
                        int comma = nm.indexOf(',');
                        if (comma > 0 && comma < nm.length() - 1) {
                            nm = nm.substring(comma + 1).trim() + " " + nm.substring(0, comma).trim();
                        }
                        if (authors.length() > 0) {
                            authors.append(" / ");
                        }
                        authors.append(nm);
                    }
                }
                String lang = "";
                JSONArray langs = o.optJSONArray("languages");
                if (langs != null && langs.length() > 0) {
                    lang = langs.optString(0, "");
                }
                JSONObject formats = o.optJSONObject("formats");
                String plain = "";
                String cover = "";
                if (formats != null) {
                    Iterator<String> fit = formats.keys();
                    while (fit.hasNext()) {
                        String key = fit.next();
                        String val = formats.optString(key, "").trim();
                        if (val.length() == 0) {
                            continue;
                        }
                        String kl = key.toLowerCase(Locale.ROOT);
                        if (plain.length() == 0 && kl.startsWith("text/plain")) {
                            plain = val;
                        }
                        if (cover.length() == 0 && kl.startsWith("image/jpeg")) {
                            cover = val;
                        }
                    }
                }
                Resource r = new Resource();
                r.id = "pg-" + id;
                r.title = title;
                r.author = authors.toString();
                r.type = "公版书";
                r.source = "古腾堡计划 · Gutendex 镜像";
                r.license = "公版书 · Public Domain";
                r.desc = "古腾堡计划公开电子文本" + (lang.length() > 0 ? " · " + lang : "")
                        + " · 下载量 " + o.optLong("download_count", 0L);
                // Prefer the canonical cache text URL (same path as searchGutenberg, deduped by id);
                // keep the mirror-provided plain-text URL as fallback only when the id looks unusual.
                r.downloadUrl = "https://www.gutenberg.org/cache/epub/" + id + "/pg" + id + ".txt";
                if (cover.length() > 0 && (cover.startsWith("http://") || cover.startsWith("https://"))) {
                    r.coverUrl = cover;
                } else if (plain.startsWith("http")) {
                    r.coverUrl = "";
                }
                out.add(r);
                added++;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- source 8: Internet Archive audio (public-domain / CC recordings and live concerts)
    private static boolean searchArchiveAudio(String q, List<Resource> out) {
        String safe = q == null ? "" : q.replace("\"", " ").replace("\\", " ").trim();
        String url = "https://archive.org/advancedsearch.php?q=" + enc("mediatype:audio AND (" + safe + ")")
                + "&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator&fl%5B%5D=description"
                + "&fl%5B%5D=licenseurl&fl%5B%5D=downloads&rows=8&page=1&output=json";
        String body = httpGet(url, 6000);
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
            long stopAt = System.currentTimeMillis() + 4500L;
            for (int i = 0; i < docs.length() && added < 6 && System.currentTimeMillis() < stopAt; i++) {
                JSONObject d = docs.optJSONObject(i);
                if (d == null) {
                    continue;
                }
                String identifier = d.optString("identifier", "").trim();
                if (identifier.length() == 0) {
                    continue;
                }
                String title = d.optString("title", "").trim();
                if (title.length() == 0) {
                    title = identifier;
                }
                String metaBody = httpGet("https://archive.org/metadata/" + enc(identifier), 2500);
                if (metaBody == null) {
                    continue;
                }
                String fileName = "";
                try {
                    JSONObject meta = new JSONObject(metaBody);
                    JSONArray files = meta.optJSONArray("files");
                    if (files != null) {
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
                            String sizeTxt = f.optString("size", "");
                            long size = 0L;
                            try {
                                size = Long.parseLong(sizeTxt);
                            } catch (Throwable ignored) {
                            }
                            if (size > 45L * 1024L * 1024L) {
                                continue;
                            }
                            fileName = name;
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (fileName.length() == 0) {
                    continue;
                }
                String creator = d.optString("creator", "").trim();
                if (creator.startsWith("[")) {
                    creator = creator.replace("[", "").replace("]", "").replace("\"", "");
                }
                String desc = d.optString("description", "");
                desc = stripHtml(desc);
                String licUrl = d.optString("licenseurl", "").trim();
                Resource r = new Resource();
                r.id = "ia-" + identifier;
                r.title = title;
                r.author = clip(creator, 40);
                r.type = "音频";
                r.source = "Internet Archive · archive.org";
                r.license = licUrl.length() > 0 ? "开放授权（见来源页）" : "公开音频（以来源页授权为准）";
                r.desc = "Internet Archive 免费公开音频" + (desc.length() > 0 ? " · " + clip(desc, 70) : "")
                        + "，加入音频资产后可在音乐页 / 混音中播放。";
                r.downloadUrl = "https://archive.org/download/" + enc(identifier) + "/" + enc(fileName);
                r.previewUrl = "https://archive.org/details/" + enc(identifier);
                // Archive.org serves an item thumbnail (album cover / item image) at services/img/<id>.
                r.coverUrl = "https://archive.org/services/img/" + enc(identifier);
                String creatorTxt = creator == null ? "" : creator.trim();
                r.metaLine = creatorTxt.length() > 0 ? "创作者 " + clip(creatorTxt, 40) : "";
                out.add(r);
                added++;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String optExt(JSONObject ext, String key) {
        if (ext == null) {
            return "";
        }
        JSONObject o = ext.optJSONObject(key);
        return o == null ? "" : o.optString("value", "");
    }

    private static void addIfAbsent(List<Resource> out, Resource r) {
        for (Resource x : out) {
            if (x.id.equals(r.id) || x.title.equals(r.title)) {
                return;
            }
        }
        out.add(r);
    }

    private static String httpGet(String urlStr, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(urlStr);
            conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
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

    /** Fetch the plain text of a discovered book (handles Wikisource extracts JSON as well as raw text). */
    private static String fetchResourceText(Resource r, int timeoutMs) {
        if (r == null || r.downloadUrl == null || r.downloadUrl.length() == 0) {
            return null;
        }
        String url = r.downloadUrl;
        if (url.startsWith("wikisource-book:")) {
            return fetchWikisourceBook(url.substring("wikisource-book:".length()), Math.max(timeoutMs, 15000));
        }
        String body = httpGet(url, timeoutMs);
        if (body == null && url.contains("gutenberg.org/cache/epub/")) {
            // v1.1.0: gutenberg.org 在部分网络下不可达时，依次尝试官方镜像。
            String path = url.substring(url.indexOf("/cache/epub/"));
            String[] mirrors = {"https://gutenberg.pglaf.org", "https://aleph.gutenberg.org"};
            for (String m : mirrors) {
                body = httpGet(m + path, Math.max(2500, timeoutMs / 2));
                if (body != null) {
                    break;
                }
            }
        }
        if (body == null) {
            return null;
        }
        if (url.contains("wikisource.org") && url.contains("prop=extracts")) {
            try {
                JSONObject j = new JSONObject(body);
                JSONObject q = j.optJSONObject("query");
                JSONObject pages = q == null ? null : q.optJSONObject("pages");
                if (pages != null) {
                    Iterator<String> it = pages.keys();
                    while (it.hasNext()) {
                        JSONObject pg = pages.optJSONObject(it.next());
                        if (pg == null || pg.has("missing")) {
                            continue;
                        }
                        String ex = pg.optString("extract", "");
                        if (ex != null && ex.trim().length() > 0) {
                            return ex;
                        }
                    }
                }
                return null;
            } catch (Throwable t) {
                return null;
            }
        }
        return body;
    }

    // ---------------------------------------------------------------- v1.3 在线曲目来源 / 许可记录（音乐信息页展示）

    private static synchronized JSONObject musicSources(Context c) {
        try {
            File f = new File(c.getApplicationContext().getFilesDir(), "music_sources.json");
            if (f.exists()) {
                String raw = Library.readText(f);
                if (raw != null && raw.trim().length() > 0) {
                    return new JSONObject(raw);
                }
            }
        } catch (Throwable ignored) {
        }
        return new JSONObject();
    }

    /** 把在线曲目的来源站点 / 作者署名 / 许可协议记录到本机，加入音乐库后在「音乐 → 信息」中展示。 */
    public static void recordTrackSource(Context c, String fileName, Resource r) {
        if (c == null || fileName == null || fileName.length() == 0 || r == null) {
            return;
        }
        try {
            JSONObject root = musicSources(c);
            JSONObject o = new JSONObject();
            o.put("title", r.title == null ? "" : r.title);
            o.put("source", r.source == null ? "" : r.source);
            o.put("author", r.author == null ? "" : r.author);
            o.put("license", r.license == null ? "" : r.license);
            o.put("page", r.previewUrl == null ? "" : r.previewUrl);
            root.put(fileName, o);
            Library.writeText(new File(c.getApplicationContext().getFilesDir(), "music_sources.json"), root.toString());
        } catch (Throwable ignored) {
        }
    }

    /** 返回该音频的来源 / 署名 / 许可说明；本机导入音频或旧记录返回空字符串。 */
    public static String trackSourceLine(Context c, String fileName) {
        if (c == null || fileName == null || fileName.length() == 0) {
            return "";
        }
        try {
            JSONObject o = musicSources(c).optJSONObject(fileName);
            if (o == null) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            String source = o.optString("source", "").trim();
            String author = o.optString("author", "").trim();
            String license = o.optString("license", "").trim();
            if (source.length() > 0) {
                sb.append("来源：").append(source);
            }
            if (author.length() > 0) {
                sb.append(sb.length() > 0 ? "\n" : "").append("作者 / 署名：").append(author);
            }
            if (license.length() > 0) {
                sb.append(sb.length() > 0 ? "\n" : "").append("许可协议：").append(license);
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** Download plain text for a discovered book and import into the local shelf (blocking). */
    public static Library.Book addToLibrary(Context c, Resource r, String text) throws Exception {
        if (r == null) {
            throw new Exception("资源不存在");
        }
        // 免费在线音乐（Openverse / 维基共享资源等）：下载音频文件并复制到本机音乐库
        if ("音频".equals(r.type)) {
            String url = r.downloadUrl == null ? "" : r.downloadUrl.trim();
            if (url.length() == 0) {
                throw new Exception("音频地址为空，无法下载");
            }
            String ext = guessAudioExt(url);
            File tmp = new File(c.getCacheDir(), "discover_audio_" + System.currentTimeMillis() + ext);
            long got = httpDownload(url, tmp, 45000);
            if (got <= 1024L) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                throw new Exception("无法下载音频（可能当前离线或来源不可达），请联网后重试");
            }
            try {
                String rawTitle = r.title == null || r.title.trim().length() == 0 ? "免费音乐" : r.title.trim();
                String rawArtist = r.author == null ? "" : r.author.trim();
                String displayName = rawArtist.length() > 0 && !rawTitle.contains(rawArtist)
                        ? rawArtist + " - " + rawTitle : rawTitle;
                String base = displayName.replaceAll("[\\\\/:*?\"<>|]", "_");
                if (base.length() > 60) {
                    base = base.substring(0, 60);
                }
                File dir = Library.musicDir(c);
                File out = new File(dir, base + ext);
                int i = 1;
                while (out.exists()) {
                    out = new File(dir, base + "_" + i + ext);
                    i++;
                }
                Library.copyFile(tmp, out);
                Prefs.setMusicTrack(c, out.getName());
                recordTrackSource(c, out.getName(), r);
                Library.Book fake = new Library.Book();
                fake.id = out.getName();
                fake.title = out.getName();
                fake.author = r.author == null ? "" : r.author;
                fake.format = "audio";
                return fake;
            } finally {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
        // AI / 本地生成的可直接读取文本
        String body = text;
        if (body == null || body.length() == 0) {
            body = fetchResourceText(r, 10000);
        }
        if (body == null || body.trim().length() < 40) {
            throw new Exception("无法下载全文（可能当前离线或来源不可达），请联网后重试");
        }
        Library.Book nb = Library.importText(c, r.title, r.author, body);
        attachCover(c, nb, r);
        return nb;
    }

    /** Download a real cover image for a newly added book (Gutenberg cover, or Open Library title cover). */
    private static void attachCover(Context c, Library.Book b, Resource r) {
        if (c == null || b == null || b.id == null || b.id.length() == 0) {
            return;
        }
        try {
            File dir = Library.bookDir(c, b.id);
            if (!dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
            File out = new File(dir, "cover.jpg");
            if (out.isFile() && out.length() > 500) {
                return;
            }
            String[] covers = coverCandidates(r);
            for (String cover : covers) {
                if (cover != null && cover.length() > 0 && tryDownloadCover(cover, out)) {
                    return;
                }
            }
            if (r != null && r.title != null && r.title.trim().length() > 0) {
                String ol = "https://covers.openlibrary.org/b/title/" + enc(r.title.trim()) + "-L.jpg?default=false";
                tryDownloadCover(ol, out);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Best-effort cover backfill for books already in the local shelf (called on a background thread). */
    public static boolean fetchCoverForBook(Context c, Library.Book b) {
        if (c == null || b == null || b.id == null || b.id.length() == 0) {
            return false;
        }
        if (Library.coverFile(c, b.id) != null) {
            return false;
        }
        try {
            File dir = Library.bookDir(c, b.id);
            if (!dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
            File out = new File(dir, "cover.jpg");
            String title = b.title == null ? "" : b.title.trim();
            if (title.length() == 0) {
                return false;
            }
            String ol = "https://covers.openlibrary.org/b/title/" + enc(title) + "-L.jpg?default=false";
            return tryDownloadCover(ol, out);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean tryDownloadCover(String url, File out) {
        File tmp = new File(out.getParentFile(), "cover.tmp");
        long n = httpDownload(url, tmp, 9000);
        if (n > 500 && isImageFile(tmp)) {
            //noinspection ResultOfMethodCallIgnored
            if (out.exists()) {
                out.delete();
            }
            if (tmp.renameTo(out)) {
                return out.isFile() && out.length() > 500;
            }
            try {
                Library.copyFile(tmp, out);
            } catch (Throwable ignored) {
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return out.isFile() && out.length() > 500;
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.delete();
        return false;
    }

    private static boolean isImageFile(File f) {
        if (f == null || !f.isFile() || f.length() < 16) {
            return false;
        }
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            byte[] h = new byte[12];
            int n = in.read(h);
            if (n < 4) {
                return false;
            }
            int b0 = h[0] & 0xFF, b1 = h[1] & 0xFF, b2 = h[2] & 0xFF, b3 = h[3] & 0xFF;
            if (b0 == 0xFF && b1 == 0xD8) {
                return true; // JPEG
            }
            if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) {
                return true; // PNG
            }
            if (b0 == 'G' && b1 == 'I' && b2 == 'F') {
                return true; // GIF
            }
            if (n >= 12 && b0 == 'R' && b1 == 'I' && b2 == 'F' && b3 == 'F') {
                return true; // WEBP
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static String guessAudioExt(String url) {
        String path = url == null ? "" : url;
        int qm = path.indexOf('?');
        if (qm >= 0) {
            path = path.substring(0, qm);
        }
        int frag = path.indexOf('#');
        if (frag >= 0) {
            path = path.substring(0, frag);
        }
        int slash = path.lastIndexOf('/');
        String file = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = file.lastIndexOf('.');
        if (dot > 0) {
            String e = file.substring(dot + 1).toLowerCase(Locale.ROOT);
            if (e.matches("mp3|ogg|oga|opus|wav|m4a|flac|aac|weba|webm")) {
                return "." + e;
            }
        }
        return ".mp3";
    }

    /** Download a binary URL to {@code out} (max 60 MB); returns bytes written or -1 on failure. */
    private static long httpDownload(String urlStr, File out, int timeoutMs) {
        HttpURLConnection conn = null;
        InputStream in = null;
        FileOutputStream fos = null;
        try {
            URL u = new URL(urlStr);
            conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "NomiReader/" + BuildInfo.VERSION);
            int code = conn.getResponseCode();
            if (code / 100 != 2) {
                return -1;
            }
            String ct = conn.getContentType();
            if (ct != null) {
                String lct = ct.toLowerCase(Locale.ROOT);
                if (lct.startsWith("text/html") || lct.startsWith("application/json") || lct.startsWith("text/xml")) {
                    return -1;
                }
            }
            in = conn.getInputStream();
            fos = new FileOutputStream(out);
            byte[] buf = new byte[16384];
            int n;
            long total = 0L;
            final long max = 60L * 1024L * 1024L;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > max) {
                    return -1;
                }
                fos.write(buf, 0, n);
            }
            fos.flush();
            return total;
        } catch (Throwable t) {
            return -1;
        } finally {
            try {
                if (fos != null) {
                    fos.close();
                }
            } catch (Throwable ignored) {
            }
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
            }
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 试听预览：读取原文 / 音频资源前部内容，用于详情页「试听」弹层（阻塞，后台调用）。 */
    public static String previewText(Context c, Resource r) throws Exception {
        if (r == null) {
            return "";
        }
        if ("音频".equals(r.type)) {
            return "♪ 免费音乐：" + r.title + "\n来源：" + r.source + " · " + r.license
                    + "\n\n点击「加入音频资产」下载到本机音乐库后，即可在音乐页 / 混音中播放。";
        }
        if (r.downloadUrl != null && r.downloadUrl.startsWith("wikisource-book:")) {
            String ex = fetchWikisourceExtract(r.downloadUrl.substring("wikisource-book:".length()), 7000);
            if (ex == null || ex.trim().length() == 0) {
                throw new Exception("无法联网获取试听片段，请稍后重试");
            }
            return clipPreview(ex);
        }
        String body = fetchResourceText(r, 8000);
        if (body == null || body.trim().length() == 0) {
            throw new Exception("无法联网获取试听片段，请稍后重试");
        }
        return clipPreview(body);
    }

    private static String clipPreview(String raw) {
        if (raw == null) {
            return "（暂无内容）";
        }
        String t = raw.replace("\r", "\n").replaceAll("\\n{2,}", "\n").trim();
        // 跳过古腾堡头部声明，找正文起点
        int start = t.indexOf("*** START");
        if (start >= 0) {
            int nl = t.indexOf('\n', start);
            if (nl > 0) {
                t = t.substring(nl + 1).trim();
            }
        }
        if (t.length() > 260) {
            t = t.substring(0, 260) + "…";
        }
        return t;
    }

    // ---------------------------------------------------------------- ratings & comments

    public static double ratingOf(Context c, String resourceId) {
        synchronized (Community.class) {
            JSONObject all = obj(data(c), "ratings");
            double base = all.optDouble(resourceId, 0);
            List<Comment> cs = comments(c, resourceId);
            double sum = 0;
            for (Comment cm : cs) {
                sum += cm.rating;
            }
            if (cs.isEmpty()) {
                return base > 0 ? base : 0;
            }
            return (sum + (base > 0 ? base * 20 : 0)) / (cs.size() + (base > 0 ? 20 : 0));
        }
    }

    public static int myRating(Context c, String resourceId) {
        synchronized (Community.class) {
            return obj(data(c), "myRatings").optInt(resourceId, 0);
        }
    }

    public static void setMyRating(Context c, String resourceId, int stars) {
        synchronized (Community.class) {
            try {
                obj(data(c), "myRatings").put(resourceId, Math.max(1, Math.min(5, stars)));
                save(c);
            } catch (Throwable ignored) {
            }
        }
    }

    public static List<Comment> comments(Context c, String resourceId) {
        List<Comment> out = new ArrayList<>();
        synchronized (Community.class) {
            JSONObject all = obj(data(c), "comments");
            JSONArray a = all.optJSONArray(resourceId);
            if (a == null) {
                return out;
            }
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Comment cm = new Comment();
                cm.id = s(o, "id");
                cm.author = s(o, "author");
                cm.text = s(o, "text");
                cm.replyTo = s(o, "replyTo");
                cm.rating = o.optInt("rating", 5);
                cm.time = o.optLong("time", 0L);
                cm.likes = o.optInt("likes", 0);
                cm.liked = o.optBoolean("liked", false);
                cm.mine = o.optBoolean("mine", false);
                out.add(cm);
            }
        }
        return out;
    }

    private static String meName(Context c) {
        AccountStore.Profile p = AccountStore.current(c);
        if (p != null && p.loggedIn) {
            if (p.nickname != null && p.nickname.length() > 0) {
                return p.nickname;
            }
            if (p.email != null && p.email.length() > 0) {
                return p.email;
            }
        }
        return "我";
    }

    public static Comment addComment(Context c, String resourceId, String text, int rating, String replyTo) {
        synchronized (Community.class) {
            Comment cm = new Comment();
            cm.id = "c" + System.currentTimeMillis();
            cm.author = meName(c);
            cm.text = text == null ? "" : text.trim();
            cm.replyTo = replyTo == null ? "" : replyTo;
            cm.rating = Math.max(1, Math.min(5, rating));
            cm.time = System.currentTimeMillis();
            cm.likes = 0;
            cm.mine = true;
            try {
                JSONObject o = new JSONObject();
                o.put("id", cm.id);
                o.put("author", cm.author);
                o.put("text", cm.text);
                o.put("replyTo", cm.replyTo);
                o.put("rating", cm.rating);
                o.put("time", cm.time);
                o.put("likes", 0);
                o.put("liked", false);
                o.put("mine", true);
                JSONObject all = obj(data(c), "comments");
                JSONArray a = all.optJSONArray(resourceId);
                if (a == null) {
                    a = new JSONArray();
                    all.put(resourceId, a);
                }
                a.put(o);
                save(c);
            } catch (Throwable ignored) {
            }
            return cm;
        }
    }

    public static void likeComment(Context c, String resourceId, String commentId) {
        synchronized (Community.class) {
            try {
                JSONObject all = obj(data(c), "comments");
                JSONArray a = all.optJSONArray(resourceId);
                if (a == null) {
                    return;
                }
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    if (commentId.equals(s(o, "id"))) {
                        boolean liked = !o.optBoolean("liked", false);
                        o.put("liked", liked);
                        o.put("likes", Math.max(0, o.optInt("likes", 0) + (liked ? 1 : -1)));
                        break;
                    }
                }
                save(c);
            } catch (Throwable ignored) {
            }
        }
    }

    public static int totalComments(Context c) {
        int n = 0;
        synchronized (Community.class) {
            JSONObject all = obj(data(c), "comments");
            Iterator<String> it = all.keys();
            while (it.hasNext()) {
                JSONArray a = all.optJSONArray(it.next());
                if (a != null) {
                    n += a.length();
                }
            }
        }
        return n;
    }

    public static int totalCommentReplies(Context c) {
        int n = 0;
        synchronized (Community.class) {
            JSONObject all = obj(data(c), "comments");
            Iterator<String> it = all.keys();
            while (it.hasNext()) {
                JSONArray a = all.optJSONArray(it.next());
                if (a == null) {
                    continue;
                }
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o != null && s(o, "replyTo").length() > 0) {
                        n++;
                    }
                }
            }
        }
        return n;
    }

    // ---------------------------------------------------------------- collections (集锦)

    public static List<CollectionItem> collections(Context c) {
        List<CollectionItem> out = new ArrayList<>();
        synchronized (Community.class) {
            JSONArray a = arr(data(c), "collections");
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                CollectionItem it = new CollectionItem();
                it.id = s(o, "id");
                it.kind = s(o, "kind");
                it.text = s(o, "text");
                it.bookId = s(o, "bookId");
                it.bookTitle = s(o, "bookTitle");
                it.chapter = o.optInt("chapter", 0);
                it.seg = o.optInt("seg", 0);
                it.colorKey = s(o, "colorKey");
                it.album = o.optString("album", "默认合集");
                it.recipeMusic = s(o, "recipeMusic");
                it.musicVol = o.optInt("musicVol", 60);
                it.recipeNoise = s(o, "recipeNoise");
                it.noiseVol = o.optInt("noiseVol", 40);
                it.narrVol = o.optInt("narrVol", 100);
                it.likes = o.optInt("likes", 0);
                it.liked = o.optBoolean("liked", false);
                it.createdAt = o.optLong("createdAt", 0L);
                out.add(it);
            }
        }
        Collections.sort(out, new Comparator<CollectionItem>() {
            @Override
            public int compare(CollectionItem a, CollectionItem b) {
                return Long.compare(b.createdAt, a.createdAt);
            }
        });
        return out;
    }

    public static CollectionItem addCollection(Context c, CollectionItem it) {
        synchronized (Community.class) {
            if (it.id == null || it.id.length() == 0) {
                it.id = "k" + System.currentTimeMillis();
            }
            it.createdAt = System.currentTimeMillis();
            try {
                JSONObject o = new JSONObject();
                o.put("id", it.id);
                o.put("kind", it.kind);
                o.put("text", it.text);
                o.put("bookId", it.bookId);
                o.put("bookTitle", it.bookTitle);
                o.put("chapter", it.chapter);
                o.put("seg", it.seg);
                o.put("colorKey", it.colorKey);
                o.put("album", it.album);
                o.put("recipeMusic", it.recipeMusic);
                o.put("musicVol", it.musicVol);
                o.put("recipeNoise", it.recipeNoise);
                o.put("noiseVol", it.noiseVol);
                o.put("narrVol", it.narrVol);
                o.put("likes", it.likes);
                o.put("liked", it.liked);
                o.put("createdAt", it.createdAt);
                arr(data(c), "collections").put(o);
                save(c);
            } catch (Throwable ignored) {
            }
            return it;
        }
    }

    public static void updateCollection(Context c, CollectionItem it) {
        synchronized (Community.class) {
            JSONArray a = arr(data(c), "collections");
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null || !it.id.equals(s(o, "id"))) {
                    continue;
                }
                try {
                    o.put("album", it.album);
                    o.put("likes", it.likes);
                    o.put("liked", it.liked);
                    o.put("text", it.text);
                } catch (Throwable ignored) {
                }
                save(c);
                return;
            }
        }
    }

    public static void deleteCollection(Context c, String id) {
        synchronized (Community.class) {
            JSONArray a = arr(data(c), "collections");
            JSONArray keep = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && !id.equals(s(o, "id"))) {
                    keep.put(o);
                }
            }
            try {
                data(c).put("collections", keep);
            } catch (Throwable ignored) {
            }
            save(c);
        }
    }

    // ---------------------------------------------------------------- AI music records

    public static List<AiTrack> aiTracks(Context c) {
        List<AiTrack> out = new ArrayList<>();
        synchronized (Community.class) {
            JSONArray a = arr(data(c), "aiTracks");
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                AiTrack t = new AiTrack();
                t.id = s(o, "id");
                t.name = s(o, "name");
                t.prompt = s(o, "prompt");
                t.tags = s(o, "tags");
                t.instrument = s(o, "instrument");
                t.bpm = o.optInt("bpm", 60);
                t.durationSec = o.optInt("durationSec", 120);
                t.filePath = s(o, "filePath");
                t.createdAt = o.optLong("createdAt", 0L);
                t.inMix = o.optBoolean("inMix", false);
                out.add(t);
            }
        }
        return out;
    }

    public static AiTrack saveAiTrack(Context c, AiTrack t) {
        synchronized (Community.class) {
            if (t.id == null || t.id.length() == 0) {
                t.id = "ai" + System.currentTimeMillis();
            }
            t.createdAt = t.createdAt == 0L ? System.currentTimeMillis() : t.createdAt;
            JSONArray a = arr(data(c), "aiTracks");
            try {
                JSONObject o = new JSONObject();
                o.put("id", t.id);
                o.put("name", t.name);
                o.put("prompt", t.prompt);
                o.put("tags", t.tags);
                o.put("instrument", t.instrument);
                o.put("bpm", t.bpm);
                o.put("durationSec", t.durationSec);
                o.put("filePath", t.filePath);
                o.put("createdAt", t.createdAt);
                o.put("inMix", t.inMix);
                boolean replaced = false;
                for (int i = 0; i < a.length(); i++) {
                    JSONObject old = a.optJSONObject(i);
                    if (old != null && t.id.equals(s(old, "id"))) {
                        a.put(i, o);
                        replaced = true;
                        break;
                    }
                }
                if (!replaced) {
                    a.put(o);
                }
                save(c);
            } catch (Throwable ignored) {
            }
            return t;
        }
    }

    public static void deleteAiTrack(Context c, String id) {
        synchronized (Community.class) {
            JSONArray a = arr(data(c), "aiTracks");
            JSONArray keep = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                if (id.equals(s(o, "id"))) {
                    try {
                        File f = new File(s(o, "filePath"));
                        if (f.exists()) {
                            f.delete();
                        }
                    } catch (Throwable ignored) {
                    }
                } else {
                    keep.put(o);
                }
            }
            try {
                data(c).put("aiTracks", keep);
            } catch (Throwable ignored) {
            }
            save(c);
        }
    }

    public static int aiGeneratedThisMonth(Context c) {
        long now = System.currentTimeMillis();
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(now);
        int month = cal.get(java.util.Calendar.MONTH);
        int year = cal.get(java.util.Calendar.YEAR);
        int n = 0;
        for (AiTrack t : aiTracks(c)) {
            java.util.Calendar tc = java.util.Calendar.getInstance();
            tc.setTimeInMillis(t.createdAt);
            if (tc.get(java.util.Calendar.MONTH) == month && tc.get(java.util.Calendar.YEAR) == year) {
                n++;
            }
        }
        return n;
    }

    public static final int AI_MONTHLY_QUOTA = 4;
}
