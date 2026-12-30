package com.nomi.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * v1.1.0 发现页 / 资源详情页的远程封面加载器：
 * <ul>
 *   <li>为书籍（古腾堡 / Gutendex 封面、Open Library 兜底）与音乐（iTunes 专辑图、Openverse 缩略图、
 *       Internet Archive 条目图、维基共享缩略图）异步加载真实封面图；</li>
 *   <li>内存 LruCache + 磁盘缓存（cacheDir/remote_covers），加载失败时保留原有的文字渐变占位封面；</li>
 *   <li>音乐没有图片时显示带音符的渐变封面，而不是纯文字排版。</li>
 * </ul>
 */
public final class RemoteCover {

    private static final LruCache<String, Bitmap> MEM = new LruCache<String, Bitmap>(16 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value == null ? 0 : Math.max(1, value.getByteCount() / 1024);
        }
    };
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService POOL = Executors.newFixedThreadPool(4, new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "nomi-cover");
            t.setDaemon(true);
            return t;
        }
    });
    /** v2.0.0 官方封面转发缓存接口：直连源站失败时经服务端白名单代理拉取（防 SSRF + 服务端磁盘缓存）。 */
    private static final String COVER_PROXY = "https://nomi-reader.duckdns.org/api/cover?url=";

    private static Bitmap loadCoverWithProxy(Context app, String url, int targetPx) {
        if (url == null || url.length() == 0) {
            return null;
        }
        Bitmap bm = loadFromDiskOrNet(app, url, targetPx);
        if (bm != null && !bm.isRecycled()) {
            return bm;
        }
        if (url.startsWith("https://")) {
            try {
                String proxy = COVER_PROXY + java.net.URLEncoder.encode(url, "UTF-8");
                bm = loadFromDiskOrNet(app, proxy, targetPx);
                if (bm != null && !bm.isRecycled()) {
                    return bm;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static final int[][] MUSIC_GRADS = {
            {0xFF2C3E7A, 0xFF161C36},
            {0xFF3A2E6E, 0xFF1B1733},
            {0xFF1F5A5A, 0xFF102A2C},
            {0xFF6B3E48, 0xFF2A1A20},
            {0xFF4A3F78, 0xFF1D1A33}
    };

    private RemoteCover() {
    }

    /**
     * Cover view with a built-in placeholder. Tries each URL in order (memory cache -> disk cache ->
     * network) and replaces the placeholder with the first image that loads successfully.
     *
     * @param music true = music note / gradient placeholder, false = book title / gradient placeholder
     */
    public static View cover(Context c, String title, String author, int wDp, int hDp, float radiusDp,
                             boolean music, String... urls) {
        Context app = c.getApplicationContext();
        final FrameLayout holder = new FrameLayout(c);
        holder.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(c, wDp), Ui.dp(c, hDp)));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.CARD2);
        bg.setCornerRadius(Ui.dp(c, radiusDp));
        holder.setBackground(bg);
        holder.setClipToOutline(true);

        View fallback = music ? musicCover(c, title, author, wDp, hDp, radiusDp)
                : Ui.bookCover(c, title, author, wDp, hDp, radiusDp);
        holder.addView(fallback, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final List<String> valid = new ArrayList<>();
        if (urls != null) {
            for (String u : urls) {
                if (u == null) {
                    continue;
                }
                String t = u.trim();
                if ((t.startsWith("http://") || t.startsWith("https://")) && !valid.contains(t)) {
                    valid.add(t);
                }
            }
        }
        if (valid.isEmpty()) {
            return holder;
        }
        final String tag = joinUrls(valid);
        holder.setTag(tag);
        final int targetPx = Math.max(128, Ui.dp(c, Math.max(wDp, hDp)) * 2);
        final String[] arr = valid.toArray(new String[0]);

        // Fast path: memory cache hit on the main thread.
        for (String u : arr) {
            Bitmap bm = MEM.get(u);
            if (bm != null && !bm.isRecycled()) {
                apply(app, holder, tag, bm);
                return holder;
            }
        }
        final String qTitle = title == null ? "" : title;
        final String qAuthor = author == null ? "" : author;
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                for (String u : arr) {
                    Bitmap bm = loadCoverWithProxy(app, u, targetPx);
                    if (bm != null && !bm.isRecycled()) {
                        MEM.put(u, bm);
                        final Bitmap fb = bm;
                        MAIN.post(new Runnable() {
                            @Override
                            public void run() {
                                apply(app, holder, tag, fb);
                            }
                        });
                        return;
                    }
                }
                // v1.2.x 修复「发现页搜索没有封面」：源站封面直链失败时，用 Open Library 搜索 API 按书名/作者查封面 ID。
                if (!music) {
                    Bitmap bm = searchOpenLibraryCover(app, qTitle, qAuthor, targetPx);
                    if (bm != null && !bm.isRecycled()) {
                        MEM.put("ol-search:" + qTitle + "|" + qAuthor, bm);
                        final Bitmap fb = bm;
                        MAIN.post(new Runnable() {
                            @Override
                            public void run() {
                                apply(app, holder, tag, fb);
                            }
                        });
                    }
                }
            }
        });
        return holder;
    }

    /** Search Open Library by title/author and load the matched cover (cover_i / isbn). */
    private static Bitmap searchOpenLibraryCover(Context app, String title, String author, int targetPx) {
        String t = title == null ? "" : title.trim();
        if (t.length() == 0) {
            return null;
        }
        Bitmap cached = MEM.get("ol-search:" + title + "|" + author);
        if (cached != null && !cached.isRecycled()) {
            return cached;
        }
        try {
            // 去掉书名末尾的版本括注后再搜
            String clean = t.replaceAll("\\s*[（(][^（()）]*[)）]\\s*$", "").trim();
            if (clean.length() == 0) {
                clean = t;
            }
            StringBuilder url = new StringBuilder("https://openlibrary.org/search.json?limit=1&fields=cover_i,isbn&title=");
            url.append(java.net.URLEncoder.encode(clean, "UTF-8"));
            if (author != null && author.trim().length() > 0) {
                url.append("&author=").append(java.net.URLEncoder.encode(author.trim(), "UTF-8"));
            }
            byte[] data = httpGet(url.toString(), 7000, 512 * 1024);
            if (data == null || data.length == 0) {
                return null;
            }
            org.json.JSONObject root = new org.json.JSONObject(new String(data, "UTF-8"));
            org.json.JSONArray docs = root.optJSONArray("docs");
            if (docs == null || docs.length() == 0) {
                return null;
            }
            org.json.JSONObject doc = docs.optJSONObject(0);
            if (doc == null) {
                return null;
            }
            java.util.List<String> tries = new ArrayList<>();
            int coverId = doc.optInt("cover_i", 0);
            if (coverId > 0) {
                tries.add("https://covers.openlibrary.org/b/id/" + coverId + "-M.jpg?default=false");
            }
            org.json.JSONArray isbns = doc.optJSONArray("isbn");
            if (isbns != null) {
                for (int i = 0; i < isbns.length() && i < 3; i++) {
                    String isbn = isbns.optString(i, "").trim();
                    if (isbn.length() >= 10) {
                        tries.add("https://covers.openlibrary.org/b/isbn/" + isbn + "-M.jpg?default=false");
                    }
                }
            }
            for (String cu : tries) {
                Bitmap bm = loadCoverWithProxy(app, cu, targetPx);
                if (bm != null && !bm.isRecycled()) {
                    return bm;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String joinUrls(List<String> urls) {
        StringBuilder sb = new StringBuilder();
        for (String u : urls) {
            if (sb.length() > 0) {
                sb.append('|');
            }
            sb.append(u);
        }
        return sb.toString();
    }

    private static void apply(Context app, FrameLayout holder, String tag, Bitmap bm) {
        if (holder == null || bm == null || bm.isRecycled()) {
            return;
        }
        Object t = holder.getTag();
        if (t == null || !tag.equals(t.toString())) {
            return; // holder was recycled for another row
        }
        if (holder.getChildCount() > 1) {
            return; // already showing a remote cover
        }
        ImageView iv = new ImageView(app);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setImageBitmap(bm);
        iv.setContentDescription("封面");
        holder.addView(iv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private static Bitmap loadFromDiskOrNet(Context app, String url, int targetPx) {
        try {
            File dir = new File(app.getCacheDir(), "remote_covers");
            if (!dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
            File f = new File(dir, sha1(url));
            if (f.isFile() && f.length() > 0) {
                Bitmap bm = decodeFile(f, targetPx);
                if (bm != null) {
                    return bm;
                }
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
            byte[] data = httpGet(url, 8000, 2 * 1024 * 1024);
            if (data == null || data.length < 100) {
                return null;
            }
            // Reject HTML error pages / JSON before trying to decode.
            String head = new String(data, 0, Math.min(64, data.length), "ISO-8859-1").trim().toLowerCase();
            if (head.startsWith("<!doctype") || head.startsWith("<html") || head.startsWith("{") || head.startsWith("[")) {
                return null;
            }
            Bitmap bm = decodeBytes(data, targetPx);
            if (bm == null) {
                return null;
            }
            File tmp = new File(dir, f.getName() + ".tmp");
            FileOutputStream fos = null;
            try {
                fos = new FileOutputStream(tmp);
                fos.write(data);
                fos.flush();
            } catch (Throwable ignored) {
            } finally {
                try {
                    if (fos != null) {
                        fos.close();
                    }
                } catch (Throwable ignored) {
                }
            }
            if (tmp.length() > 0) {
                if (f.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
                if (!tmp.renameTo(f)) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            }
            return bm;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Bitmap decodeFile(File f, int targetPx) {
        try {
            BitmapFactory.Options b = new BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), b);
            if (b.outWidth <= 0 || b.outHeight <= 0) {
                return null;
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sampleFor(b.outWidth, b.outHeight, targetPx);
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Bitmap decodeBytes(byte[] data, int targetPx) {
        try {
            BitmapFactory.Options b = new BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, b);
            if (b.outWidth <= 0 || b.outHeight <= 0) {
                return null;
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sampleFor(b.outWidth, b.outHeight, targetPx);
            return BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int sampleFor(int w, int h, int target) {
        int sample = 1;
        int min = Math.min(w, h);
        int lim = Math.max(1, target);
        while (min / sample > lim * 2) {
            sample *= 2;
        }
        return sample;
    }

    private static byte[] httpGet(String urlStr, int timeoutMs, int maxBytes) {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            String current = urlStr;
            for (int hop = 0; hop < 4; hop++) {
                URL u = new URL(current);
                conn = (HttpURLConnection) u.openConnection();
                conn.setConnectTimeout(timeoutMs);
                conn.setReadTimeout(timeoutMs);
                // 手动跟随 3xx：Android 的 HttpURLConnection 不会自动跟随 http↔https 或跨域跳转
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) NomiReader/" + BuildInfo.VERSION);
                conn.setRequestProperty("Accept", "image/*,application/json,*/*;q=0.8");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                    }
                    conn = null;
                    if (loc == null || loc.length() == 0) {
                        return null;
                    }
                    current = new URL(u, loc).toString();
                    continue;
                }
                if (code / 100 != 2) {
                    return null;
                }
                String ct = conn.getContentType();
                if (ct != null) {
                    String l = ct.toLowerCase();
                    if (l.contains("text/html")) {
                        return null;
                    }
                }
                in = conn.getInputStream();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() > maxBytes) {
                        return null;
                    }
                }
                return bos.toByteArray();
            }
            return null;
        } catch (Throwable t) {
            return null;
        } finally {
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

    private static String sha1(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format("%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(s.hashCode());
        }
    }

    /** Gradient + music-note placeholder used when a music item has no artwork URL or it fails to load. */
    private static View musicCover(Context c, String title, String author, int wDp, int hDp, float radiusDp) {
        int[] g = MUSIC_GRADS[Math.abs((title == null ? "" : title).hashCode()) % MUSIC_GRADS.length];
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{g[0], g[1]});
        d.setCornerRadius(Ui.dp(c, radiusDp));
        box.setBackground(d);
        box.setPadding(Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3));
        TextView note = new TextView(c);
        note.setText("♪");
        note.setTextColor(0xEEFFFFFF);
        note.setTypeface(Ui.SANS_BOLD);
        note.setTextSize(Math.max(14f, Math.min(30f, wDp / 3.2f)));
        note.setGravity(Gravity.CENTER);
        note.setIncludeFontPadding(false);
        box.addView(note);
        boolean small = Math.min(wDp, hDp) < 52;
        if (!small && title != null && title.trim().length() > 0) {
            TextView tv = new TextView(c);
            tv.setText(title.trim());
            tv.setTextColor(0xE6FFFFFF);
            tv.setTextSize(Math.max(8f, Math.min(11f, wDp / 7.5f)));
            tv.setGravity(Gravity.CENTER);
            tv.setMaxLines(2);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tv.setPadding(0, Ui.dp(c, 3), 0, 0);
            box.addView(tv);
        }
        return box;
    }
}
