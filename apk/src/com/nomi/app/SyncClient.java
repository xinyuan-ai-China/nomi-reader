package com.nomi.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Backup & sync: the payload (progress, bookmarks, history, reading preferences) is exported as JSON
 * and can be synced to the signed-in account service ("account") or pushed to / pulled from a
 * user-configured WebDAV folder or a custom HTTP endpoint. 诺眠 ships no built-in server address:
 * files never leave the device unless the user logs in to their own account service or configures
 * an endpoint.
 */
public final class SyncClient {

    private static final String NAME = "nomi_sync";
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Runnable pendingPush;

    public static class Config {
        /** account | off | webdav | http; missing value defaults to "account". */
        public String type = "account";
        public String url = "";
        public String username = "";
        public String password = "";
        public String token = "";
        public String remotePath = "nomi/sync.json";
        public long lastSyncAt = 0L;
        public String lastStatus = "";
    }

    /** Internal IOException whose message is already a user-facing Chinese message. */
    private static class SyncIOException extends IOException {
        SyncIOException(String message) {
            super(message);
        }
    }

    public static class Result {
        public boolean ok = false;
        public String message = "";
        public int count = 0;
    }

    private SyncClient() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static synchronized Config config(Context c) {
        SharedPreferences p = sp(c);
        Config cfg = new Config();
        // Fresh installs (or installs that never saved sync settings) default to account cloud sync;
        // an explicitly saved "off" from an older version stays off.
        cfg.type = p.getString("type", "account");
        if (cfg.type == null || cfg.type.trim().length() == 0) {
            cfg.type = "account";
        }
        cfg.url = p.getString("url", "");
        cfg.username = p.getString("username", "");
        cfg.password = p.getString("password", "");
        cfg.token = p.getString("token", "");
        cfg.remotePath = p.getString("remotePath", "nomi/sync.json");
        cfg.lastSyncAt = p.getLong("lastSyncAt", 0L);
        cfg.lastStatus = p.getString("lastStatus", "");
        return cfg;
    }

    public static synchronized void saveConfig(Context c, Config cfg) {
        if (cfg == null) {
            return;
        }
        Config old = config(c);
        String type = cfg.type == null || cfg.type.trim().length() == 0 ? old.type : cfg.type.trim();
        sp(c).edit()
                .putString("type", type)
                .putString("url", cfg.url == null ? "" : cfg.url.trim())
                .putString("username", cfg.username == null ? "" : cfg.username.trim())
                .putString("password", cfg.password == null ? "" : cfg.password)
                .putString("token", cfg.token == null ? "" : cfg.token.trim())
                .putString("remotePath", cfg.remotePath == null || cfg.remotePath.trim().length() == 0 ? "nomi/sync.json" : cfg.remotePath.trim())
                .putLong("lastSyncAt", cfg.lastSyncAt > 0 ? cfg.lastSyncAt : old.lastSyncAt)
                .putString("lastStatus", cfg.lastStatus != null && cfg.lastStatus.length() > 0 ? cfg.lastStatus : old.lastStatus)
                .apply();
    }

    /**
     * True when the selected sync type has everything it needs: account sync requires a signed-in
     * account with a configured server URL; WebDAV / custom HTTP require a non-empty URL.
     */
    public static boolean configured(Context c) {
        Config cfg = config(c);
        if ("off".equals(cfg.type)) {
            return false;
        }
        if ("account".equals(cfg.type)) {
            return AccountStore.sessionToken(c).length() > 0 && AccountStore.serverUrl(c).length() > 0;
        }
        return cfg.url != null && cfg.url.trim().length() > 0;
    }

    private static String notConfiguredMessage(Config cfg) {
        if (cfg != null && "account".equals(cfg.type)) {
            return "请先在「我的」登录账号";
        }
        return "尚未配置同步端点";
    }

    private static void noteStatus(Context c, String status) {
        sp(c).edit().putString("lastStatus", status == null ? "" : status).apply();
    }

    private static String nowText() {
        return new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date());
    }

    // ------------------------------------------------------------------ export / import payload

    public static String exportAll(Context c) {
        try {
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("exportedAt", System.currentTimeMillis());
            AccountStore.Profile p = AccountStore.current(c);
            JSONObject acc = new JSONObject();
            acc.put("nickname", p.loggedIn ? p.nickname : "");
            acc.put("email", p.loggedIn ? p.email : "");
            root.put("account", acc);

            JSONObject books = new JSONObject();
            for (Library.Book b : Library.list(c)) {
                JSONObject o = new JSONObject();
                o.put("title", b.title);
                o.put("author", b.author);
                o.put("lastChapter", b.lastChapter);
                o.put("lastSeg", b.lastSeg);
                o.put("readChapter", b.readChapter);
                o.put("readSeg", b.readSeg);
                o.put("updatedAt", System.currentTimeMillis());
                books.put(b.id, o);
            }
            root.put("books", books);
            root.put("bookmarks", Bookmarks.exportJson(c));
            root.put("history", History.exportJson(c));

            JSONObject pr = new JSONObject();
            pr.put("font_size", (double) Prefs.fontSize(c));
            pr.put("read_line_spacing", (double) Prefs.readLineSpacing(c));
            pr.put("read_para_spacing", (double) Prefs.readParaSpacing(c));
            pr.put("read_theme", Prefs.readTheme(c));
            pr.put("read_font", Prefs.readFont(c));
            pr.put("read_indent", Prefs.readIndent(c));
            pr.put("read_margin", (double) Prefs.readMargin(c));
            pr.put("playback_speed", (double) Prefs.playbackSpeed(c));
            pr.put("voice_pitch", (double) Prefs.voicePitch(c));
            root.put("prefs", pr);
            return root.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    public static int importAll(Context c, String json) throws Exception {
        JSONObject root = new JSONObject(json);
        int count = 0;

        JSONObject books = root.optJSONObject("books");
        if (books != null) {
            List<Library.Book> local = Library.list(c);
            Iterator<String> keys = books.keys();
            while (keys.hasNext()) {
                String remoteId = keys.next();
                JSONObject o = books.optJSONObject(remoteId);
                if (o == null) {
                    continue;
                }
                Library.Book target = null;
                for (Library.Book b : local) {
                    if (b.id.equals(remoteId)) {
                        target = b;
                        break;
                    }
                }
                if (target == null) {
                    String title = o.optString("title", "");
                    String author = o.optString("author", "");
                    for (Library.Book b : local) {
                        if (b.title != null && b.title.equals(title) && (b.author == null ? "" : b.author).equals(author)) {
                            target = b;
                            break;
                        }
                    }
                }
                if (target == null) {
                    continue; // this book is not on this device
                }
                boolean applied = false;
                int lc = o.optInt("lastChapter", 0);
                int ls = o.optInt("lastSeg", 0);
                if ((lc > 0 || ls > 0) && (target.lastChapter != lc || target.lastSeg != ls)) {
                    Library.updateProgress(c, target.id, lc, ls);
                    applied = true;
                }
                int rc = o.optInt("readChapter", 0);
                int rs = o.optInt("readSeg", 0);
                if ((rc > 0 || rs > 0) && (target.readChapter != rc || target.readSeg != rs)) {
                    Library.updateReadProgress(c, target.id, rc, rs);
                    applied = true;
                }
                if (applied) {
                    count++;
                }
            }
        }

        JSONArray bms = root.optJSONArray("bookmarks");
        if (bms != null) {
            count += Bookmarks.importJson(c, bms);
        }
        JSONArray hist = root.optJSONArray("history");
        if (hist != null) {
            History.importJson(c, hist);
        }
        JSONObject pr = root.optJSONObject("prefs");
        if (pr != null) {
            applyPrefs(c, pr);
        }
        return count;
    }

    private static void applyPrefs(Context c, JSONObject pr) {
        try {
            if (pr.has("font_size")) {
                double v = pr.optDouble("font_size", Prefs.fontSize(c));
                Prefs.setFontSize(c, (float) Math.max(12, Math.min(34, v)));
            }
            if (pr.has("read_line_spacing")) {
                Prefs.setReadLineSpacing(c, (float) pr.optDouble("read_line_spacing", Prefs.readLineSpacing(c)));
            }
            if (pr.has("read_para_spacing")) {
                Prefs.setReadParaSpacing(c, (float) pr.optDouble("read_para_spacing", Prefs.readParaSpacing(c)));
            }
            if (pr.has("read_margin")) {
                Prefs.setReadMargin(c, (float) pr.optDouble("read_margin", Prefs.readMargin(c)));
            }
            if (pr.has("read_theme")) {
                String t = pr.optString("read_theme", Prefs.readTheme(c));
                if (t.length() > 0) {
                    Prefs.setReadTheme(c, t);
                }
            }
            if (pr.has("read_font")) {
                String t = pr.optString("read_font", Prefs.readFont(c));
                if (t.length() > 0) {
                    Prefs.setReadFont(c, t);
                }
            }
            if (pr.has("read_indent")) {
                Prefs.setReadIndent(c, pr.optBoolean("read_indent", Prefs.readIndent(c)));
            }
            if (pr.has("playback_speed")) {
                Prefs.setPlaybackSpeed(c, (float) pr.optDouble("playback_speed", Prefs.playbackSpeed(c)));
            }
            if (pr.has("voice_pitch")) {
                Prefs.setVoicePitch(c, (float) pr.optDouble("voice_pitch", Prefs.voicePitch(c)));
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ HTTP

    private static String endpoint(Config cfg) {
        String url = cfg.url == null ? "" : cfg.url.trim();
        if ("webdav".equals(cfg.type) && url.endsWith("/")) {
            String path = cfg.remotePath == null ? "" : cfg.remotePath.trim();
            while (path.startsWith("/")) {
                path = path.substring(1);
            }
            return url + path;
        }
        return url;
    }

    private static class Resp {
        int code;
        String body = "";
    }

    /** Account cloud sync endpoint: {server}/api/v1/sync (empty when no server is configured). */
    private static String accountSyncUrl(Context c) {
        String base = AccountStore.serverUrl(c);
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.length() == 0) {
            return "";
        }
        return base + "/api/v1/sync";
    }

    /** Extracts the server's Chinese error message from an account-service error body. */
    private static String accountError(String body) {
        if (body == null || body.trim().length() == 0) {
            return "";
        }
        try {
            JSONObject o = new JSONObject(body);
            return o.optString("error", "");
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * Account transport. Blocking. On HTTP 401 the cached account session is invalidated and a
     * "登录已失效，请重新登录" IOException is thrown.
     */
    private static Resp request(Context c, Config cfg, String method, byte[] body, boolean allow404) throws IOException {
        boolean account = "account".equals(cfg.type);
        String target = account ? accountSyncUrl(c) : endpoint(cfg);
        if (target.length() == 0) {
            throw new SyncIOException(account ? "请先登录账号并填写账号服务地址" : "同步地址为空");
        }
        if (account && AccountStore.sessionToken(c).length() == 0) {
            throw new SyncIOException(AccountStore.MSG_SESSION_EXPIRED);
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(target).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestMethod(method);
            conn.setUseCaches(false);
            conn.setRequestProperty("Accept", "application/json");
            if (account) {
                conn.setRequestProperty("Authorization", "Bearer " + AccountStore.sessionToken(c));
            } else if ("webdav".equals(cfg.type)) {
                String user = cfg.username == null ? "" : cfg.username;
                String pass = cfg.password == null ? "" : cfg.password;
                String token = Base64.encodeToString((user + ":" + pass).getBytes("UTF-8"), Base64.NO_WRAP);
                conn.setRequestProperty("Authorization", "Basic " + token);
            } else if (cfg.token != null && cfg.token.trim().length() > 0) {
                conn.setRequestProperty("Authorization", "Bearer " + cfg.token.trim());
            }
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setFixedLengthStreamingMode(body.length);
                OutputStream os = conn.getOutputStream();
                try {
                    os.write(body);
                } finally {
                    os.close();
                }
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            Resp r = new Resp();
            r.code = code;
            if (in != null) {
                try {
                    byte[] data = readAll(in, MAX_BYTES);
                    r.body = new String(data, "UTF-8");
                } finally {
                    try {
                        in.close();
                    } catch (IOException ignored) {
                    }
                }
            }
            if (allow404 && !account && code == 404) {
                return r;
            }
            if (code < 200 || code >= 300) {
                if (account) {
                    if (code == 401) {
                        AccountStore.invalidateSession(c);
                        throw new SyncIOException(AccountStore.MSG_SESSION_EXPIRED);
                    }
                    String msg = accountError(r.body);
                    throw new SyncIOException(msg.length() > 0 ? msg : "账号云同步失败（HTTP " + code + "）");
                }
                String extra = r.body == null ? "" : r.body.replaceAll("\\s+", " ").trim();
                if (extra.length() > 80) {
                    extra = extra.substring(0, 80) + "…";
                }
                throw new SyncIOException("HTTP " + code + (extra.length() > 0 ? "：" + extra : ""));
            }
            return r;
        } catch (SyncIOException e) {
            throw e;
        } catch (java.net.SocketTimeoutException e) {
            if (account) {
                throw new SyncIOException("连接账号服务器超时，请检查网络后重试");
            }
            throw e;
        } catch (IOException e) {
            if (account) {
                throw new SyncIOException("无法连接账号服务器，请检查服务地址和网络");
            }
            throw e;
        } catch (Throwable t) {
            if (account) {
                throw new SyncIOException("无法连接账号服务器，请检查服务地址和网络");
            }
            throw new IOException(t.getMessage() == null ? t.toString() : t.getMessage());
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        int total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > max) {
                throw new SyncIOException("远端数据过大");
            }
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    // ------------------------------------------------------------------ account envelope helpers

    private static JSONObject parseObject(String body, String emptyMessage) throws IOException {
        if (body == null || body.trim().length() == 0) {
            throw new SyncIOException(emptyMessage);
        }
        try {
            return new JSONObject(body);
        } catch (Throwable t) {
            throw new SyncIOException("账号服务器返回了无法识别的内容");
        }
    }

    /** GET /api/v1/sync response: {ok, data, updatedAt}; returns data or null when the cloud is empty. */
    private static JSONObject accountRemoteData(String body) throws IOException {
        JSONObject env = parseObject(body, "账号服务器返回了空响应");
        if (!env.optBoolean("ok", true)) {
            String msg = env.optString("error", "");
            throw new SyncIOException(msg.length() > 0 ? msg : "账号云同步失败");
        }
        return env.optJSONObject("data");
    }

    /** PUT /api/v1/sync response: expects {ok: true}. */
    private static void ensureOk(String body) throws IOException {
        JSONObject env = parseObject(body, "账号服务器返回了空响应");
        if (!env.optBoolean("ok", true)) {
            String msg = env.optString("error", "");
            throw new SyncIOException(msg.length() > 0 ? msg : "账号云同步失败");
        }
    }

    // ------------------------------------------------------------------ sync operations (blocking)

    public static Result push(Context c) throws Exception {
        Result r = new Result();
        if (!MeTab.isProActive(c)) {
            r.ok = false;
            r.message = "云同步为 NOMI PRO 赞助权益，请先在「我的 → NOMI PRO」开通或兑换";
            return r;
        }
        Config cfg = config(c);
        if (!configured(c)) {
            r.message = notConfiguredMessage(cfg);
            return r;
        }
        boolean account = "account".equals(cfg.type);
        byte[] data = exportAll(c).getBytes("UTF-8");
        Resp resp = request(c, cfg, "PUT", data, false);
        if (account) {
            ensureOk(resp.body);
        }
        r.ok = true;
        r.message = account ? "已上传到账号云端" : "已上传到远端";
        long now = System.currentTimeMillis();
        sp(c).edit().putLong("lastSyncAt", now).putString("lastStatus", "上传成功 " + nowText()).apply();
        return r;
    }

    public static Result pull(Context c) throws Exception {
        Result r = new Result();
        if (!MeTab.isProActive(c)) {
            r.ok = false;
            r.message = "云同步为 NOMI PRO 赞助权益，请先在「我的 → NOMI PRO」开通或兑换";
            return r;
        }
        Config cfg = config(c);
        if (!configured(c)) {
            r.message = notConfiguredMessage(cfg);
            return r;
        }
        boolean account = "account".equals(cfg.type);
        Resp resp = request(c, cfg, "GET", null, true);
        String remote = null;
        if (account) {
            JSONObject data = accountRemoteData(resp.body);
            if (data != null) {
                remote = data.toString();
            }
        } else if (resp.code != 404 && resp.body != null && resp.body.trim().length() > 0) {
            remote = resp.body;
        }
        if (remote == null) {
            r.ok = true;
            r.message = account ? "云端暂无数据" : "远端暂无数据";
            return r;
        }
        r.count = importAll(c, remote);
        r.ok = true;
        r.message = "已拉取 " + r.count + " 项";
        sp(c).edit().putLong("lastSyncAt", System.currentTimeMillis()).putString("lastStatus", "拉取成功 " + nowText()).apply();
        return r;
    }

    public static Result sync(Context c) throws Exception {
        Result r = new Result();
        if (!MeTab.isProActive(c)) {
            r.ok = false;
            r.message = "云同步与三方云盘接口为 NOMI PRO 赞助权益，请先在「我的 → NOMI PRO」开通或兑换";
            return r;
        }
        Config cfg = config(c);
        if (!configured(c)) {
            r.ok = false;
            r.message = notConfiguredMessage(cfg);
            return r;
        }
        boolean account = "account".equals(cfg.type);
        try {
            String remote = null;
            Resp resp = request(c, cfg, "GET", null, true);
            if (account) {
                // Wrapper {ok, data, updatedAt}; data is null when the cloud has no document yet.
                JSONObject data = accountRemoteData(resp.body);
                if (data != null) {
                    remote = data.toString();
                }
            } else if (resp.code != 404 && resp.body != null && resp.body.trim().length() > 0) {
                remote = resp.body;
            }
            int count = 0;
            if (remote != null) {
                try {
                    count += importAll(c, remote);
                } catch (Throwable te) {
                    throw new SyncIOException("云端同步数据格式有误，无法合并");
                }
            }
            byte[] merged = exportAll(c).getBytes("UTF-8");
            Resp putResp = request(c, cfg, "PUT", merged, false);
            if (account) {
                ensureOk(putResp.body);
            }
            r.ok = true;
            r.count = count;
            if (remote == null) {
                r.message = account ? "已上传本机数据（云端此前为空）" : "已上传本机数据（远端此前为空）";
            } else {
                r.message = "已合并并同步 " + count + " 项";
            }
            sp(c).edit().putLong("lastSyncAt", System.currentTimeMillis()).putString("lastStatus", "同步成功 " + nowText()).apply();
            return r;
        } catch (Throwable t) {
            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
            if (msg.length() > 120) {
                msg = msg.substring(0, 120) + "…";
            }
            r.ok = false;
            r.message = msg;
            noteStatus(c, "同步失败：" + msg);
            return r;
        }
    }

    /** Debounced background push after local changes; silently ignores when sync is not configured. */
    public static void schedulePush(final Context c) {
        final Context app = c.getApplicationContext();
        if (!MeTab.isProActive(app)) {
            return;
        }
        if (!configured(app)) {
            return;
        }
        MAIN.postDelayed(new Runnable() {
            @Override
            public void run() {
                final Context ctx = app;
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Config cfg = config(ctx);
                            if (!configured(ctx)) {
                                return;
                            }
                            Result r = push(ctx);
                            if (!r.ok) {
                                noteStatus(ctx, "自动同步失败：" + nowText());
                            }
                        } catch (Throwable t) {
                            noteStatus(ctx, "自动同步失败：" + nowText());
                        }
                    }
                }, "nomi-sync-push").start();
            }
        }, 4000);
    }

    // ------------------------------------------------------------------ local backup files

    private static List<File> backupDirs(Context c) {
        List<File> dirs = new ArrayList<>();
        try {
            File ext = c.getApplicationContext().getExternalFilesDir(null);
            if (ext != null) {
                dirs.add(ext);
            }
        } catch (Throwable ignored) {
        }
        dirs.add(new File(c.getApplicationContext().getFilesDir(), "backups"));
        return dirs;
    }

    public static File exportToFile(Context c) {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String data = exportAll(c);
        File dir = backupDirs(c).get(0);
        File out = new File(dir, "nomi-backup-" + stamp + ".json");
        try {
            if (!dir.exists()) {
                dir.mkdirs();
            }
            OutputStream os = new FileOutputStream(out);
            try {
                os.write(data.getBytes("UTF-8"));
            } finally {
                os.close();
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    public static List<File> listBackups(Context c) {
        List<File> out = new ArrayList<>();
        for (File dir : backupDirs(c)) {
            File[] fs = dir.listFiles();
            if (fs == null) {
                continue;
            }
            for (File f : fs) {
                if (f.isFile() && f.getName().startsWith("nomi-backup-") && f.getName().endsWith(".json") && !out.contains(f)) {
                    out.add(f);
                }
            }
        }
        Collections.sort(out, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        return out;
    }

    public static String readFile(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            return new String(readAll(in, MAX_BYTES), "UTF-8");
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }
}
