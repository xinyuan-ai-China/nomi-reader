package com.nomi.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSession;
import org.json.JSONArray;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Server-backed account store for 诺眠.
 *
 * <p>Accounts live on the fixed official 诺眠 account service ({@link #DEFAULT_SERVER_URL}).
 * This class only persists the current session token, a cached copy of the current user object
 * and a random per-install device id in SharedPreferences ({@code nomi_account}). Passwords are
 * never stored locally and no longer exist: login / registration happens exclusively through
 * email verification codes. Legacy local-only accounts are ignored and purged.
 *
 * <p>All network methods here are blocking and must be called off the main thread. They throw
 * {@link ApiException} with a user-presentable Chinese message. Storage-only helpers
 * ({@link #current(Context)}, {@link #serverUrl(Context)}, ...) are cheap and safe on the main thread.
 */
public final class AccountStore {

    private static final String NAME = "nomi_account";
    private static final String KEY_SERVER = "server_url";
    private static final String KEY_TOKEN = "session_token";
    private static final String KEY_USER = "user";
    private static final String KEY_DEVICE_ID = "device_id";
    /** Last account that owned the local data (uid, or lower-case email). Survives 401 invalidation. */
    private static final String KEY_OWNER = "last_owner";
    /** True when the latest login wiped local data because a different account signed in. */
    private static volatile boolean switchedAccount = false;
    // Legacy local-only keys from older versions; never used as credentials again.
    private static final String LEGACY_ACCOUNTS = "accounts";
    private static final String LEGACY_CURRENT = "current_uid";

    private static final int CONNECT_TIMEOUT_MS = 12000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int LOGOUT_TIMEOUT_MS = 5000;
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;

    /** Verification-code purposes accepted by POST /api/v1/auth/email-code. */
    public static final String PURPOSE_LOGIN = "login";
    public static final String PURPOSE_CHANGE_EMAIL = "change_email";
    public static final String PURPOSE_DELETE = "delete";

    /**
     * Official Nomi account + cloud sync service. The client is locked to this server so users never
     * need to enter an address and session tokens can never be redirected to a third-party server.
     */
    public static final String DEFAULT_SERVER_URL = "https://nomi-reader.duckdns.org";

    /** Unified message shown whenever the server rejects the cached session (HTTP 401). */
    public static final String MSG_SESSION_EXPIRED = "登录已失效，请重新登录";

    private static final String MSG_NETWORK = "无法连接账号服务器，请检查网络后重试";
    private static final String MSG_TIMEOUT = "连接账号服务器超时，请检查网络后重试";
    private static final String MSG_BAD_URL = "账号服务地址格式不正确，请检查后重试";
    private static final String MSG_BAD_RESPONSE = "账号服务器返回了无法识别的内容，请稍后重试";
    private static final String MSG_NO_SERVER = "请先填写账号服务地址";

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern CODE = Pattern.compile("^\\d{6}$");

    /** Cached profile of the signed-in account; an empty instance means "not logged in". */
    public static class Profile {
        public boolean loggedIn = false;
        public String uid = "";
        public String nickname = "";
        public String email = "";
        public String signature = "";
        public long createdAt = 0L;
        public boolean emailVerified = false;
        public long updatedAt = 0L;
        /** NOMI PRO is server-authoritative: active only while proActive && proUntil > now. */
        public boolean proActive = false;
        public long proUntil = 0L;
        public String proPlan = "";
        public String proSource = "";
        /** True when this login auto-created a brand-new account (server returns created=true). */
        public boolean created = false;
    }

    /** Result of sending an email verification code. */
    public static class CodeResult {
        public int expiresIn = 600;
        /** Only present when the server runs in development mode without SMTP; empty otherwise. */
        public String devCode = "";
    }

    /** A NOMI PRO payment order created on the server. */
    public static class Order {
        public String orderId = "";
        public String plan = "";
        public int amountFen = 0;
        public int days = 0;
        public String status = "";
        public String payUrl = "";
        public boolean mock = false;
        public long expiresAt = 0L;
        public long paidAt = 0L;
        public boolean proActive = false;
        public long proUntil = 0L;
        public String proPlan = "";
    }

    /** A manual sponsor claim for the static WeChat collection QR (remark code + admin review). */
    public static class SponsorClaim {
        public String claimId = "";
        public String plan = "";
        public String planLabel = "";
        public int amountFen = 0;
        public int days = 0;
        public String remarkCode = "";
        /** created / pending / approved / rejected / canceled */
        public String status = "";
        public String payerName = "";
        public String userNote = "";
        public String adminNote = "";
        public long createdAt = 0L;
        public long submittedAt = 0L;
        public long reviewedAt = 0L;
    }

    /** A signed-in device recorded by the server. */
    public static class Device {
        public String deviceId = "";
        public String name = "";
        public String platform = "";
        public long firstSeen = 0L;
        public long lastSeen = 0L;
        public boolean current = false;
        public boolean active = false;
    }

    /** Checked failure with a Chinese message that can be shown to the user directly. */
    public static class ApiException extends Exception {
        /** HTTP status code, or 0 for validation / local / network failures. */
        public final int status;
        /** Machine-readable error code from the server (may be empty). */
        public final String code;

        public ApiException(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code == null ? "" : code;
        }

        public boolean isSessionExpired() {
            return status == 401;
        }
    }

    private AccountStore() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    private static String str(JSONObject o, String key) {
        if (o == null || o.isNull(key)) {
            return "";
        }
        return o.optString(key, "");
    }

    private static Profile toProfile(JSONObject o) {
        Profile p = new Profile();
        p.loggedIn = true;
        p.uid = str(o, "id");
        if (p.uid.length() == 0) {
            p.uid = str(o, "uid");
        }
        p.nickname = str(o, "nickname");
        p.email = str(o, "email");
        p.signature = str(o, "signature");
        p.emailVerified = o != null && o.optBoolean("emailVerified", false);
        p.createdAt = o == null ? 0L : o.optLong("createdAt", 0L);
        p.updatedAt = o == null ? 0L : o.optLong("updatedAt", 0L);
        p.proUntil = o == null ? 0L : o.optLong("proUntil", 0L);
        p.proActive = o != null && o.optBoolean("proActive", false);
        p.proPlan = str(o, "proPlan");
        p.proSource = str(o, "proSource");
        return p;
    }

    private static Order toOrder(JSONObject o) throws ApiException {
        if (o == null) {
            throw new ApiException(200, "bad_response", "账号服务器返回的数据不完整，请检查服务端版本");
        }
        Order out = new Order();
        out.orderId = str(o, "orderId");
        out.plan = str(o, "plan");
        out.amountFen = o.optInt("amountFen", 0);
        out.days = o.optInt("days", 0);
        out.status = str(o, "status");
        out.payUrl = str(o, "payUrl");
        out.mock = o.optBoolean("mock", false);
        out.expiresAt = o.optLong("expiresAt", 0L);
        out.paidAt = o.optLong("paidAt", 0L);
        out.proActive = o.optBoolean("proActive", false);
        out.proUntil = o.optLong("proUntil", 0L);
        out.proPlan = str(o, "proPlan");
        return out;
    }

    private static SponsorClaim toSponsorClaim(JSONObject o) throws ApiException {
        if (o == null) {
            throw new ApiException(200, "bad_response", "账号服务器返回的数据不完整，请检查服务端版本");
        }
        SponsorClaim c = new SponsorClaim();
        c.claimId = str(o, "claimId");
        c.plan = str(o, "plan");
        c.planLabel = str(o, "planLabel");
        c.amountFen = o.optInt("amountFen", 0);
        c.days = o.optInt("days", 0);
        c.remarkCode = str(o, "remarkCode");
        c.status = str(o, "status");
        c.payerName = str(o, "payerName");
        c.userNote = str(o, "userNote");
        c.adminNote = str(o, "adminNote");
        c.createdAt = o.optLong("createdAt", 0L);
        c.submittedAt = o.optLong("submittedAt", 0L);
        c.reviewedAt = o.optLong("reviewedAt", 0L);
        return c;
    }

    private static void purgeLegacy(SharedPreferences p) {
        try {
            if (p.contains(LEGACY_ACCOUNTS) || p.contains(LEGACY_CURRENT)) {
                p.edit().remove(LEGACY_ACCOUNTS).remove(LEGACY_CURRENT).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ local session state

    /**
     * Cached signed-in profile. Returns a logged-in Profile only when a session token is stored;
     * otherwise an empty Profile (loggedIn = false). Legacy local accounts are never returned.
     */
    public static synchronized Profile current(Context c) {
        SharedPreferences p = sp(c);
        String token = p.getString(KEY_TOKEN, "");
        if (token == null || token.length() == 0) {
            purgeLegacy(p);
            return new Profile();
        }
        String raw = p.getString(KEY_USER, "");
        if (raw != null && raw.length() > 0) {
            try {
                JSONObject u = new JSONObject(raw);
                return toProfile(u);
            } catch (Throwable ignored) {
            }
        }
        // Token exists but the cached user object is missing/corrupt: still logged in.
        Profile out = new Profile();
        out.loggedIn = true;
        return out;
    }

    /** Official account server base URL. Always fixed; legacy custom addresses are ignored. */
    public static synchronized String serverUrl(Context c) {
        return DEFAULT_SERVER_URL;
    }

    /**
     * Validates and normalizes an account server URL: trims whitespace, removes trailing slashes and
     * requires an http:// or https:// scheme with a host.
     *
     * @throws IllegalArgumentException with a Chinese message when the address is not usable
     */
    public static String normalizeServerUrl(String raw) {
        String u = raw == null ? "" : raw.trim();
        if (u.length() == 0) {
            throw new IllegalArgumentException(MSG_NO_SERVER);
        }
        for (int i = 0; i < u.length(); i++) {
            if (Character.isWhitespace(u.charAt(i))) {
                throw new IllegalArgumentException("账号服务地址不能包含空格");
            }
        }
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        String lower = u.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            throw new IllegalArgumentException("账号服务地址需以 http:// 或 https:// 开头");
        }
        if (u.indexOf('?') >= 0 || u.indexOf('#') >= 0) {
            throw new IllegalArgumentException("账号服务地址不能包含 ? 或 #");
        }
        try {
            URL url = new URL(u);
            String host = url.getHost();
            if (host == null || host.length() == 0) {
                throw new IllegalArgumentException(MSG_BAD_URL);
            }
        } catch (MalformedURLException e) {
            throw new IllegalArgumentException(MSG_BAD_URL);
        }
        return u;
    }

    /**
     * Kept for source compatibility. The account server is fixed to {@link #DEFAULT_SERVER_URL};
     * any custom value is ignored and never replaces the official endpoint.
     */
    public static synchronized void setServerUrl(Context c, String raw) {
        sp(c).edit().putString(KEY_SERVER, DEFAULT_SERVER_URL).apply();
    }

    /** Current session token (empty when logged out). For SyncClient's account transport. */
    public static synchronized String sessionToken(Context c) {
        String t = sp(c).getString(KEY_TOKEN, "");
        return t == null ? "" : t;
    }

    /** True when a session token is stored. */
    public static boolean isLoggedIn(Context c) {
        return sessionToken(c).length() > 0;
    }

    /**
     * Stable per-device id used for the per-account device limit (max 3 devices).
     * v1.2.0+: prefer a deterministic id derived from ANDROID_ID (stable across app reinstall / data clear
     * on the same phone + signing key), so logging in repeatedly or installing a new test APK never burns
     * another device slot; existing installs keep their previously stored id. Falls back to a random UUID.
     */
    public static synchronized String deviceId(Context c) {
        SharedPreferences p = sp(c);
        String id = p.getString(KEY_DEVICE_ID, "");
        if (id == null || id.length() == 0) {
            String derived = "";
            try {
                String androidId = android.provider.Settings.Secure.getString(
                        c.getApplicationContext().getContentResolver(),
                        android.provider.Settings.Secure.ANDROID_ID);
                if (androidId != null && androidId.length() >= 6 && !"9774d56d682e549c".equalsIgnoreCase(androidId)) {
                    String h = TtsProviders.md5("nomi-device|" + androidId + "|" + c.getPackageName());
                    derived = "a" + h.substring(0, 23);
                }
            } catch (Throwable ignored) {
            }
            if (derived.length() == 0) {
                derived = "a" + UUID.randomUUID().toString().replace("-", "").substring(0, 23);
            }
            id = derived;
            p.edit().putString(KEY_DEVICE_ID, id).commit();
        }
        return id;
    }

    /** Short display form of the device id, e.g. a1b2c3d4e5f6. */
    public static String shortDeviceId(String id) {
        String s = id == null ? "" : id.trim();
        return s.length() <= 12 ? s : s.substring(0, 12) + "…";
    }

    /** Human-friendly device name; kept ASCII so it is always a valid HTTP header value. */
    private static String deviceName() {
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        String name = "Android " + model;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < 60; i++) {
            char ch = name.charAt(i);
            sb.append(ch >= 0x20 && ch < 0x7f ? ch : '_');
        }
        return sb.toString().trim();
    }

    /** Clears the cached session (token + user) but keeps the configured server URL. */
    public static synchronized void invalidateSession(Context c) {
        sp(c).edit().remove(KEY_TOKEN).remove(KEY_USER).apply();
    }

    private static Profile saveSession(Context c, String token, JSONObject user) throws ApiException {
        if (token == null || token.length() == 0 || user == null) {
            throw new ApiException(200, "bad_response", "账号服务器返回的数据不完整，请检查服务端版本");
        }
        sp(c).edit().putString(KEY_TOKEN, token).putString(KEY_USER, user.toString()).apply();
        return toProfile(user);
    }

    private static Profile saveUser(Context c, JSONObject user) throws ApiException {
        if (user == null) {
            throw new ApiException(200, "bad_response", "账号服务器返回的数据不完整，请检查服务端版本");
        }
        sp(c).edit().putString(KEY_USER, user.toString()).apply();
        return toProfile(user);
    }

    // ------------------------------------------------------------------ validation helpers

    private static String normEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    private static void validateEmail(String mail) throws ApiException {
        if (mail == null || mail.length() == 0) {
            throw new ApiException(0, "invalid_email", "请填写邮箱");
        }
        if (!EMAIL.matcher(mail).matches()) {
            throw new ApiException(0, "invalid_email", "请填写正确的邮箱地址");
        }
    }

    private static void validateCode(String code) throws ApiException {
        if (code == null || !CODE.matcher(code).matches()) {
            throw new ApiException(0, "invalid_code", "请输入 6 位数字验证码");
        }
    }

    private static void validateNickname(String nickname) throws ApiException {
        String nick = nickname == null ? "" : nickname.trim();
        if (nick.length() == 0) {
            throw new ApiException(0, "invalid_nickname", "请填写昵称");
        }
        if (nick.length() > 30) {
            throw new ApiException(0, "invalid_nickname", "昵称不能超过 30 个字符");
        }
    }

    private static void put(JSONObject o, String key, Object value) throws ApiException {
        try {
            o.put(key, value);
        } catch (JSONException e) {
            throw new ApiException(0, "json_error", "请求数据构造失败，请重试");
        }
    }

    // ------------------------------------------------------------------ account API (blocking)

    /** Sends a 6-digit email verification code for login / change_email / delete. Blocking. */
    public static CodeResult sendEmailCode(Context c, String email, String purpose) throws ApiException {
        String mail = normEmail(email);
        if (!PURPOSE_LOGIN.equals(purpose) && !PURPOSE_CHANGE_EMAIL.equals(purpose)
                && !PURPOSE_DELETE.equals(purpose)) {
            throw new ApiException(0, "invalid_purpose", "不支持的验证码用途");
        }
        validateEmail(mail);
        boolean auth = PURPOSE_CHANGE_EMAIL.equals(purpose) || PURPOSE_DELETE.equals(purpose);
        JSONObject body = new JSONObject();
        put(body, "email", mail);
        put(body, "purpose", purpose);
        JSONObject r = apiRequest(c, "POST", "/auth/email-code", body, auth, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        CodeResult out = new CodeResult();
        out.expiresIn = r.optInt("expiresIn", 600);
        out.devCode = str(r, "devCode");
        return out;
    }

    /**
     * Email-code login / auto-register: verify the 6-digit code sent with PURPOSE_LOGIN.
     * Existing email logs in; a new email is registered automatically (optional nickname) and logged in.
     * Blocking.
     */
    public static Profile loginWithCode(Context c, String email, String code, String nickname) throws ApiException {
        String mail = normEmail(email);
        String cd = code == null ? "" : code.trim();
        String nick = nickname == null ? "" : nickname.trim();
        validateEmail(mail);
        validateCode(cd);
        if (nick.length() > 30) {
            throw new ApiException(0, "invalid_nickname", "昵称不能超过 30 个字符");
        }
        JSONObject body = new JSONObject();
        put(body, "email", mail);
        put(body, "code", cd);
        if (nick.length() > 0) {
            put(body, "nickname", nick);
        }
        // v1.2.0+: 设备信息同时放在请求体，避免部分代理 / 网关过滤自定义 X-Device-* 头导致服务端无法识别同一台手机；
        // replaceOldest 表示额度已满时允许服务端下线最早登录的旧设备，避免同一手机反复安装测试包后把自己锁在门外。
        put(body, "deviceId", deviceId(c));
        put(body, "deviceName", deviceName());
        put(body, "platform", "android");
        put(body, "deviceModel", Build.MANUFACTURER + " " + Build.MODEL);
        put(body, "replaceOldest", true);
        JSONObject r = apiRequest(c, "POST", "/auth/login-code", body, false, false, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        JSONObject user = r.optJSONObject("user");
        // v1.1.0: 同一台设备切换到另一个账号时，先彻底清除前一个账号留在本机的全部个人数据，
        // 防止新账号看到前号主的书架、进度、书签、评论/集锦、偏好、云盘与 AI 配置等信息。
        String newOwner = ownerKeyOf(user);
        String prevOwner = previousOwner(c);
        if (prevOwner.length() > 0 && newOwner.length() > 0 && !prevOwner.equals(newOwner)) {
            purgeLocalUserData(c);
            switchedAccount = true;
        }
        Profile p = saveSession(c, str(r, "token"), user);
        p.created = r.optBoolean("created", false);
        if (newOwner.length() > 0) {
            try {
                sp(c).edit().putString(KEY_OWNER, newOwner).commit();
            } catch (Throwable ignored) {
            }
        }
        return p;
    }

    /** Returns true once if the last login switched to another account and wiped local data. */
    public static boolean consumeAccountSwitched() {
        boolean v = switchedAccount;
        switchedAccount = false;
        return v;
    }

    private static String ownerKeyOf(JSONObject o) {
        if (o == null) {
            return "";
        }
        String uid = str(o, "id");
        if (uid.length() == 0) {
            uid = str(o, "uid");
        }
        if (uid.length() > 0) {
            return "u:" + uid;
        }
        String mail = normEmail(str(o, "email"));
        return mail.length() > 0 ? "e:" + mail : "";
    }

    private static String previousOwner(Context c) {
        try {
            String o = sp(c).getString(KEY_OWNER, "");
            if (o != null && o.length() > 0) {
                return o;
            }
            String raw = sp(c).getString(KEY_USER, "");
            if (raw != null && raw.length() > 0) {
                return ownerKeyOf(new JSONObject(raw));
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /**
     * Best-effort server-side token revocation followed by wiping every piece of local user data
     * (v1.1.0) so the next account signed in on this device can never see the previous owner's
     * books, audio, playlists, progress, bookmarks, comments/collections, preferences, cloud-drive
     * credentials or AI keys. Never throws and always clears local state, even when offline.
     */
    public static void logout(Context c) {
        try {
            String token = sessionToken(c);
            if (token.length() > 0) {
                apiRequest(c, "POST", "/auth/logout", null, true, false, LOGOUT_TIMEOUT_MS, LOGOUT_TIMEOUT_MS);
            }
        } catch (Throwable ignored) {
            // Best effort only: local logout always succeeds.
        } finally {
            try {
                purgeLocalUserData(c);
            } catch (Throwable ignored) {
            }
            invalidateSession(c);
        }
    }

    /**
     * Wipes all user-owned local data: books/media/playlists/covers/downloads, community data,
     * bookmarks/history, every SharedPreferences file (preferences, sync config, cloud-drive
     * credentials, AI API key, account token/profile, favourites, ad prefs), caches and databases.
     * Only the install-level random device id (and the extracted offline TTS data in filesDir/tts)
     * are kept. Callers should restart the app process afterwards to drop in-memory caches.
     */
    public static void purgeLocalUserData(Context c) {
        if (c == null) {
            return;
        }
        Context app = c.getApplicationContext();
        String device = "";
        try {
            device = sp(app).getString(KEY_DEVICE_ID, "");
        } catch (Throwable ignored) {
        }
        // 1) Stop every playback layer / foreground service so the previous owner's media stops now.
        try {
            Ambience.stop();
        } catch (Throwable ignored) {
        }
        try {
            SleepTimer.cancel();
        } catch (Throwable ignored) {
        }
        try {
            app.stopService(new android.content.Intent(app, PlaybackService.class));
        } catch (Throwable ignored) {
        }
        try {
            app.stopService(new android.content.Intent(app, MusicService.class));
        } catch (Throwable ignored) {
        }
        // 2) Clear every SharedPreferences store (in-memory cache + disk).
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
        names.add("nomi");
        names.add("nomi_ui");
        names.add(NAME);
        names.add("nomi_sync");
        names.add("nomi_cloud");
        names.add("nomi_bookmarks");
        names.add("nomi_history");
        names.add("nomi_ad");
        try {
            File spDir = new File(app.getApplicationInfo().dataDir, "shared_prefs");
            File[] fs = spDir.listFiles();
            if (fs != null) {
                for (File f : fs) {
                    String n = f.getName();
                    if (n.endsWith(".xml")) {
                        names.add(n.substring(0, n.length() - 4));
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        for (String n : names) {
            try {
                app.getSharedPreferences(n, Context.MODE_PRIVATE).edit().clear().commit();
            } catch (Throwable ignored) {
            }
        }
        // Restore the install-level random device id (not user content).
        if (device != null && device.length() > 0) {
            try {
                sp(app).edit().putString(KEY_DEVICE_ID, device).commit();
            } catch (Throwable ignored) {
            }
        }
        // 3) Delete all user files, caches and databases (keep filesDir/tts: extracted offline voice data).
        deleteChildren(app.getFilesDir(), "tts");
        deleteChildren(app.getCacheDir(), null);
        try {
            deleteChildren(app.getNoBackupFilesDir(), null);
        } catch (Throwable ignored) {
        }
        try {
            deleteChildren(new File(app.getApplicationInfo().dataDir, "databases"), null);
        } catch (Throwable ignored) {
        }
        try {
            deleteChildren(app.getExternalFilesDir(null), null);
        } catch (Throwable ignored) {
        }
        try {
            deleteChildren(app.getExternalCacheDir(), null);
        } catch (Throwable ignored) {
        }
    }

    private static void deleteChildren(File dir, String keepName) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        File[] fs = dir.listFiles();
        if (fs == null) {
            return;
        }
        for (File f : fs) {
            if (keepName != null && keepName.equals(f.getName())) {
                continue;
            }
            deleteRecursive(f);
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        if (f.isDirectory()) {
            File[] fs = f.listFiles();
            if (fs != null) {
                for (File x : fs) {
                    deleteRecursive(x);
                }
            }
        }
        try {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Fetches the current user (GET /auth/me), refreshes the cached profile and returns it. Blocking.
     * A 401 response clears the cached session before throwing.
     */
    public static Profile refresh(Context c) throws ApiException {
        JSONObject r = apiRequest(c, "GET", "/auth/me", null, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        return saveUser(c, r.optJSONObject("user"));
    }

    /**
     * Updates nickname / signature (POST /account; the server also accepts PATCH /account, but
     * plain HttpURLConnection on the JVM rejects the PATCH method, so POST is used universally).
     * Blocking.
     */
    public static Profile updateProfile(Context c, String nickname, String signature) throws ApiException {
        String nick = nickname == null ? "" : nickname.trim();
        String sig = signature == null ? "" : signature.trim();
        validateNickname(nick);
        if (sig.length() > 100) {
            throw new ApiException(0, "invalid_signature", "个性签名最多 100 个字符");
        }
        JSONObject body = new JSONObject();
        put(body, "nickname", nick);
        put(body, "signature", sig);
        JSONObject r = apiRequest(c, "POST", "/account", body, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        return saveUser(c, r.optJSONObject("user"));
    }

    /** Changes the account email after verifying a code sent to the new address (POST /account/email). Blocking. */
    public static Profile changeEmail(Context c, String newEmail, String code) throws ApiException {
        String mail = normEmail(newEmail);
        String cd = code == null ? "" : code.trim();
        validateEmail(mail);
        validateCode(cd);
        JSONObject body = new JSONObject();
        put(body, "newEmail", mail);
        put(body, "code", cd);
        JSONObject r = apiRequest(c, "POST", "/account/email", body, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        return saveUser(c, r.optJSONObject("user"));
    }

    /**
     * Permanently deletes the cloud account, all sessions, devices, orders and cloud sync data
     * (DELETE /account) after verifying the email code. Clears the local session on success. Blocking.
     */
    public static void deleteAccount(Context c, String code) throws ApiException {
        String cd = code == null ? "" : code.trim();
        validateCode(cd);
        JSONObject body = new JSONObject();
        put(body, "code", cd);
        apiRequest(c, "DELETE", "/account", body, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        try {
            purgeLocalUserData(c);
        } catch (Throwable ignored) {
        }
        invalidateSession(c);
    }

    // ------------------------------------------------------------------ devices

    /** Lists devices signed in to the current account (GET /account/devices). Blocking. */
    public static List<Device> listDevices(Context c) throws ApiException {
        JSONObject r = apiRequest(c, "GET", "/account/devices", null, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        List<Device> out = new ArrayList<>();
        JSONArray arr = r.optJSONArray("devices");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Device d = new Device();
                d.deviceId = str(o, "deviceId");
                d.name = str(o, "name");
                d.platform = str(o, "platform");
                d.firstSeen = o.optLong("firstSeen", 0L);
                d.lastSeen = o.optLong("lastSeen", 0L);
                d.current = o.optBoolean("current", false);
                d.active = o.optBoolean("active", false);
                out.add(d);
            }
        }
        return out;
    }

    /** Removes another device from the account (DELETE /account/devices). Blocking. */
    public static void removeDevice(Context c, String deviceId) throws ApiException {
        String id = deviceId == null ? "" : deviceId.trim();
        if (id.length() == 0) {
            throw new ApiException(0, "invalid_device", "缺少设备 ID");
        }
        JSONObject body = new JSONObject();
        put(body, "deviceId", id);
        apiRequest(c, "DELETE", "/account/devices", body, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
    }

    // ------------------------------------------------------------------ preference portrait

    /** Loads the saved preference portrait (GET /account/portrait). Blocking. */
    public static JSONObject getPortrait(Context c) throws ApiException {
        JSONObject r = apiRequest(c, "GET", "/account/portrait", null, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        JSONObject p = r.optJSONObject("portrait");
        return p == null ? new JSONObject() : p;
    }

    /** Saves the preference portrait (POST /account/portrait). Only tags / opt-in flags. Blocking. */
    public static JSONObject savePortrait(Context c, JSONObject portrait) throws ApiException {
        if (portrait == null) {
            throw new ApiException(0, "invalid_portrait", "内容偏好数据格式不正确");
        }
        JSONObject r = apiRequest(c, "POST", "/account/portrait", portrait, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        JSONObject p = r.optJSONObject("portrait");
        return p == null ? new JSONObject() : p;
    }

    // ------------------------------------------------------------------ NOMI PRO / payment

    /** Creates a WeChat Pay order for the given plan ("month" or "year"). Blocking. */
    public static Order createOrder(Context c, String plan) throws ApiException {
        String pid = plan == null ? "" : plan.trim();
        if (!"month".equals(pid) && !"year".equals(pid)) {
            throw new ApiException(0, "invalid_plan", "请选择有效的会员方案");
        }
        JSONObject body = new JSONObject();
        put(body, "plan", pid);
        JSONObject r = apiRequest(c, "POST", "/pay/orders", body, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        return toOrder(r.optJSONObject("order"));
    }

    /** Polls one order (GET /pay/orders/{id}); the server also queries WeChat when still pending. Blocking. */
    public static Order getOrder(Context c, String orderId) throws ApiException {
        String id = orderId == null ? "" : orderId.trim();
        if (id.length() == 0) {
            throw new ApiException(0, "invalid_order", "缺少订单号");
        }
        JSONObject r = apiRequest(c, "GET", "/pay/orders/" + id, null, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        return toOrder(r.optJSONObject("order"));
    }

    /** Development-only mock payment (POST /pay/mock/{id}); requires server NOMI_PAY_MOCK=1 + dev mode. Blocking. */
    public static Order mockPay(Context c, String orderId) throws ApiException {
        String id = orderId == null ? "" : orderId.trim();
        if (id.length() == 0) {
            throw new ApiException(0, "invalid_order", "缺少订单号");
        }
        JSONObject r = apiRequest(c, "POST", "/pay/mock/" + id, null, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        return toOrder(r.optJSONObject("order"));
    }

    /** Redeems a NOMI PRO code (POST /pay/redeem) and returns the refreshed profile. Blocking. */
    public static Profile redeem(Context c, String code) throws ApiException {
        String cd = code == null ? "" : code.trim();
        if (cd.length() < 4) {
            throw new ApiException(0, "invalid_code", "请输入会员兑换码");
        }
        JSONObject body = new JSONObject();
        put(body, "code", cd);
        JSONObject r = apiRequest(c, "POST", "/pay/redeem", body, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        JSONObject user = r.optJSONObject("user");
        if (user != null) {
            return saveUser(c, user);
        }
        return refresh(c);
    }

    // -- 个人收款码赞助（过渡方案：备注码 + 作者人工核对） -------------------

    /** Lists this account's sponsor claims, newest first. Blocking. */
    public static List<SponsorClaim> listSponsorClaims(Context c) throws ApiException {
        JSONObject r = apiRequest(c, "GET", "/pay/sponsor-claims", null, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        List<SponsorClaim> out = new ArrayList<>();
        JSONArray arr = r.optJSONArray("claims");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                try {
                    out.add(toSponsorClaim(arr.optJSONObject(i)));
                } catch (ApiException ignored) {
                }
            }
        }
        return out;
    }

    /** Creates (or returns the already active) sponsor claim for the plan; remark code comes from server. Blocking. */
    public static SponsorClaim createSponsorClaim(Context c, String plan) throws ApiException {
        String pid = plan == null ? "" : plan.trim();
        if (!"month".equals(pid) && !"year".equals(pid)) {
            throw new ApiException(0, "invalid_plan", "请选择有效的赞助方案");
        }
        JSONObject body = new JSONObject();
        put(body, "plan", pid);
        JSONObject r = apiRequest(c, "POST", "/pay/sponsor-claims", body, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        return toSponsorClaim(r.optJSONObject("claim"));
    }

    /** Marks a claim as paid and sends the optional payer hint for manual matching. Blocking. */
    public static SponsorClaim submitSponsorClaim(Context c, String claimId, String payerName, String userNote) throws ApiException {
        String id = claimId == null ? "" : claimId.trim();
        if (id.length() == 0) {
            throw new ApiException(0, "invalid_claim", "缺少赞助记录编号");
        }
        JSONObject body = new JSONObject();
        put(body, "payerName", payerName == null ? "" : payerName.trim());
        put(body, "userNote", userNote == null ? "" : userNote.trim());
        JSONObject r = apiRequest(c, "POST", "/pay/sponsor-claims/" + id + "/submit", body, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        return toSponsorClaim(r.optJSONObject("claim"));
    }

    /** Cancels an unpaid / unreviewed claim so the user can pick another plan. Blocking. */
    public static SponsorClaim cancelSponsorClaim(Context c, String claimId) throws ApiException {
        String id = claimId == null ? "" : claimId.trim();
        if (id.length() == 0) {
            throw new ApiException(0, "invalid_claim", "缺少赞助记录编号");
        }
        JSONObject body = new JSONObject();
        JSONObject r = apiRequest(c, "POST", "/pay/sponsor-claims/" + id + "/cancel", body, true, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        return toSponsorClaim(r.optJSONObject("claim"));
    }

    /** Downloads the server-hosted sponsor QR image (JPEG bytes) so the QR can be rotated without an app update. Blocking. */
    public static byte[] fetchSponsorQr(Context c) throws Exception {
        String base = serverUrl(c);
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(base + "/sponsor-qr.jpg").openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setUseCaches(false);
            if (conn.getResponseCode() != 200) {
                throw new IOException("HTTP " + conn.getResponseCode());
            }
            InputStream in = conn.getInputStream();
            try {
                return readAll(in, 2 * 1024 * 1024);
            } finally {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------------ HTTP plumbing

    /**
     * Performs one JSON request against {@code {server}/api/v1 + path}. Handles UTF-8 bodies,
     * non-2xx JSON errors ({@code error} / {@code code}), 401 session invalidation for authenticated
     * calls and maps transport failures to friendly Chinese messages. Every request carries the
     * device id / name headers so the server can enforce the per-account device limit.
     */
    private static JSONObject apiRequest(Context c, String method, String path, JSONObject body, boolean auth,
                                         boolean clearOn401, int connectTimeout, int readTimeout) throws ApiException {
        String base = serverUrl(c);
        if (base.length() == 0) {
            throw new ApiException(0, "no_server", MSG_NO_SERVER);
        }
        String token = "";
        if (auth) {
            token = sessionToken(c);
            if (token.length() == 0) {
                invalidateSession(c);
                throw new ApiException(401, "unauthorized", MSG_SESSION_EXPIRED);
            }
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String target = base + "/api/v1" + path;
        final String host = hostOf(base);

        byte[] payload = null;
        if (body != null) {
            try {
                payload = body.toString().getBytes("UTF-8");
            } catch (Exception e) {
                throw new ApiException(0, "json_error", "请求数据构造失败，请重试");
            }
        }

        HttpURLConnection conn = null;
        int code = 0;
        String respBody = "";
        final int maxAttempts = 3;
        Throwable lastErr = null;
        String ipBase = null;
        boolean usedIpFallback = false;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            conn = null;
            try {
                // v1.2.0 修复：首次走域名；若域名解析失败 / HTTPS 握手被重置，后续重试自动改用
                // DoH（或内置最近已知 IP）直连官方服务器 IP，并携带 Host 头与按域名校验证书。
                String reqUrl = target;
                boolean viaIp = false;
                if (attempt > 0 && isOfficialHost(host)) {
                    if (ipBase == null) {
                        ipBase = fallbackBaseIp(base, host);
                    }
                    if (ipBase.length() > 0) {
                        reqUrl = ipBase + "/api/v1" + path;
                        viaIp = true;
                    }
                }
                conn = (HttpURLConnection) new URL(reqUrl).openConnection();
                if (viaIp) {
                    usedIpFallback = true;
                    if (conn instanceof HttpsURLConnection) {
                        ((HttpsURLConnection) conn).setHostnameVerifier(new HostnameVerifier() {
                            @Override
                            public boolean verify(String hostname, SSLSession session) {
                                try {
                                    return HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session);
                                } catch (Throwable t) {
                                    return false;
                                }
                            }
                        });
                    }
                    conn.setRequestProperty("Host", host);
                }
                conn.setConnectTimeout(attempt == 0 ? connectTimeout : Math.min(connectTimeout, 10000));
                conn.setReadTimeout(readTimeout);
                conn.setRequestMethod(method);
                conn.setUseCaches(false);
                // 不复用连接：部分网络/运营商会对长连接或 TLS 会话票据直接 RST，自动重试时使用全新连接。
                conn.setRequestProperty("Connection", "close");
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("Accept-Charset", "UTF-8");
                String devId = deviceId(c);
                String devName = deviceName();
                conn.setRequestProperty("X-Device-Id", devId);
                conn.setRequestProperty("X-Device-Name", devName);
                conn.setRequestProperty("X-Device-Platform", "android");
                // 兼容别名：个别网关 / 旧版服务可能只读取以下头之一
                conn.setRequestProperty("X-Nomi-Device-Id", devId);
                conn.setRequestProperty("X-Nomi-Device-Name", devName);
                conn.setRequestProperty("X-Client-Version", BuildInfo.VERSION);
                if (auth) {
                    conn.setRequestProperty("Authorization", "Bearer " + token);
                }
                if (payload != null) {
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    // Do NOT use setFixedLengthStreamingMode here: on an error response some
                    // HttpURLConnection implementations cannot expose the error body in streaming
                    // mode, which would hide the server's Chinese error message.
                    OutputStream os = conn.getOutputStream();
                    try {
                        os.write(payload);
                        os.flush();
                    } finally {
                        try {
                            os.close();
                        } catch (IOException ignored) {
                        }
                    }
                }
                code = conn.getResponseCode();
                InputStream in = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
                respBody = "";
                if (in != null) {
                    try {
                        respBody = new String(readAll(in, MAX_RESPONSE_BYTES), "UTF-8");
                    } finally {
                        try {
                            in.close();
                        } catch (IOException ignored) {
                        }
                    }
                }
                lastErr = null;
                break;
            } catch (MalformedURLException e) {
                throw new ApiException(0, "bad_url", MSG_BAD_URL);
            } catch (IllegalArgumentException e) {
                throw new ApiException(0, "bad_url", MSG_BAD_URL);
            } catch (Throwable e) {
                lastErr = e;
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                    }
                    conn = null;
                }
                if (attempt < maxAttempts - 1) {
                    try {
                        Thread.sleep(attempt == 0 ? 350L : 900L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            } finally {
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        if (lastErr != null) {
            ApiException ex = transportError(lastErr, base);
            if (usedIpFallback) {
                // 已尝试直连 IP 仍失败：在提示中保留可定位原因并注明已尝试直连
                throw new ApiException(0, ex.code, ex.getMessage() + "（已自动重试并尝试 IP 直连）");
            }
            throw ex;
        }

        JSONObject json = null;
        boolean parsed = false;
        if (respBody != null && respBody.trim().length() > 0) {
            try {
                json = new JSONObject(respBody);
                parsed = true;
            } catch (Throwable ignored) {
                json = null;
                parsed = false;
            }
        }

        if (code >= 200 && code < 300) {
            if (!parsed) {
                throw new ApiException(code, "bad_response", MSG_BAD_RESPONSE);
            }
            if (!json.optBoolean("ok", true)) {
                String err = str(json, "error");
                throw new ApiException(code, str(json, "code"), err.length() > 0 ? err : "操作失败，请稍后重试");
            }
            return json;
        }

        String err = json != null ? str(json, "error") : "";
        String errCode = json != null ? str(json, "code") : "";
        if (code == 401 && auth && clearOn401) {
            invalidateSession(c);
            throw new ApiException(401, errCode.length() > 0 ? errCode : "unauthorized", MSG_SESSION_EXPIRED);
        }
        if (err.length() == 0) {
            err = fallbackError(code);
        }
        throw new ApiException(code, errCode, err);
    }

    /** v1.2.0 修复：最近已知的官方账号服务器 IP（GCP 静态 IP），仅在 DoH 也失败时作为最后兜底。 */
    private static final String[] FALLBACK_HOST_IPS = {"34.55.249.222"};
    private static final long IP_CACHE_MS = 6L * 3600L * 1000L;
    private static volatile String cachedOfficialIp = "";
    private static volatile long cachedOfficialIpAt = 0L;

    private static boolean isOfficialHost(String host) {
        return host != null && host.equalsIgnoreCase(hostOf(DEFAULT_SERVER_URL));
    }

    private static String hostOf(String base) {
        try {
            return new URL(base).getHost();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 把 https://nomi-reader.duckdns.org 替换为 https://<ip>（保留协议；base 不含端口与路径）。 */
    private static String fallbackBaseIp(String base, String host) {
        String ip = resolveOfficialIp(host);
        if (ip.length() == 0) {
            return "";
        }
        int scheme = base.indexOf("://");
        if (scheme < 0) {
            return "";
        }
        return base.substring(0, scheme + 3) + ip;
    }

    /**
     * 解析官方账号服务器 IP：先查 6 小时内存缓存，再尝试多个公共 DoH（JSON）接口，
     * 全部失败时回退到内置的最近已知 IP。仅在普通域名请求已经失败后才调用，不增加正常网络下的延迟。
     */
    private static String resolveOfficialIp(String host) {
        long now = System.currentTimeMillis();
        // 官方服务器为 GCP 静态 IP：优先立即使用最近已知 IP，避免在 DNS 被污染的网络上卡在 DoH 超时；
        // 若以后服务器 IP 变更，可清空 FALLBACK_HOST_IPS 让下方 DoH 自动解析生效。
        if (FALLBACK_HOST_IPS.length > 0) {
            String ip = FALLBACK_HOST_IPS[0];
            cachedOfficialIp = ip;
            cachedOfficialIpAt = now;
            return ip;
        }
        String cached = cachedOfficialIp;
        if (cached.length() > 0 && now - cachedOfficialIpAt < IP_CACHE_MS && now >= cachedOfficialIpAt) {
            return cached;
        }
        String[] dohUrls = {
                "https://223.5.5.5/resolve?name=" + host + "&type=1",
                "https://1.1.1.1/dns-query?name=" + host + "&type=A",
                "https://8.8.8.8/resolve?name=" + host + "&type=A",
                "https://dns.alidns.com/resolve?name=" + host + "&type=1",
                "https://doh.pub/dns-query?name=" + host + "&type=A"
        };
        for (String u : dohUrls) {
            try {
                String body = dohGet(u, 2800);
                if (body == null || body.length() == 0) {
                    continue;
                }
                JSONObject o = new JSONObject(body);
                JSONArray ans = o.optJSONArray("Answer");
                if (ans == null) {
                    continue;
                }
                for (int i = 0; i < ans.length(); i++) {
                    JSONObject a = ans.optJSONObject(i);
                    if (a == null) {
                        continue;
                    }
                    int type = a.optInt("type", 0);
                    String data = a.optString("data", a.optString("ip", "")).trim();
                    if ((type == 1 || type == 0) && data.matches("^\\d{1,3}(\\.\\d{1,3}){3}$")) {
                        cachedOfficialIp = data;
                        cachedOfficialIpAt = now;
                        return data;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (FALLBACK_HOST_IPS.length > 0) {
            String ip = FALLBACK_HOST_IPS[0];
            cachedOfficialIp = ip;
            cachedOfficialIpAt = now;
            return ip;
        }
        return "";
    }

    /** 轻量 DoH GET：请求 JSON 格式 DNS 应答，2.8 秒超时，最多读取 32 KiB。 */
    private static String dohGet(String urlStr, int timeoutMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setRequestMethod("GET");
            c.setUseCaches(false);
            c.setRequestProperty("Connection", "close");
            c.setRequestProperty("Accept", "application/dns-json");
            c.setRequestProperty("User-Agent", "NomiReader/" + BuildInfo.VERSION);
            if (c.getResponseCode() != 200) {
                return null;
            }
            InputStream in = c.getInputStream();
            try {
                return new String(readAll(in, 32 * 1024), "UTF-8");
            } finally {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) {
                try {
                    c.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 把底层网络异常映射为可定位的中文提示（DNS / 超时 / HTTPS 握手或连接重置 / 连接被拒绝）。 */
    private static ApiException transportError(Throwable t, String base) {
        String host = base;
        try {
            host = new URL(base).getHost();
        } catch (Throwable ignored) {
        }
        String msg = t == null ? "" : (t.getMessage() == null ? "" : t.getMessage());
        String low = msg.toLowerCase(java.util.Locale.ROOT);
        String cls = t == null ? "" : t.getClass().getSimpleName();
        if (t instanceof SocketTimeoutException || low.contains("timeout") || low.contains("timed out")) {
            return new ApiException(0, "timeout", "连接账号服务器超时（" + host + "）。已自动重试 3 次仍未成功：请检查 Wi-Fi / 移动数据、关闭异常代理或稍后再试。");
        }
        if (t instanceof UnknownHostException || low.contains("unable to resolve host") || low.contains("no address associated")) {
            return new ApiException(0, "dns", "无法解析账号服务器域名（" + host + "）。请检查当前网络的 DNS 或代理设置后重试。");
        }
        boolean ssl = cls.contains("SSL") || cls.contains("Handshake") || cls.contains("Certificate")
                || low.contains("ssl") || low.contains("handshake") || low.contains("certificate") || low.contains("certpath");
        if (ssl) {
            return new ApiException(0, "tls", "与账号服务器建立 HTTPS 安全连接失败（" + host + "，TLS 握手被重置或证书异常）。已自动重试 3 次：如处于校园网 / 公司网络 / 代理环境，请切换网络或稍后再试。");
        }
        if (t instanceof java.net.ConnectException || low.contains("connection refused")) {
            return new ApiException(0, "connect", "无法连接账号服务器（" + host + "）：目标端口拒绝连接或被防火墙拦截，请切换网络后重试。");
        }
        if (low.contains("reset") || low.contains("broken pipe") || low.contains("unexpected end") || low.contains("eof")) {
            return new ApiException(0, "reset", "网络连接被中断（" + host + "：连接被重置）。已自动重试 3 次：请检查网络稳定性、关闭代理或稍后再试。");
        }
        String detail = msg.length() > 80 ? msg.substring(0, 80) + "…" : msg;
        return new ApiException(0, "network", "无法连接账号服务器（" + host + "）：" + (detail.length() > 0 ? detail : "网络不可用") + "。请检查网络后重试。");
    }

    private static String fallbackError(int code) {
        switch (code) {
            case 400:
                return "请求参数有误，请检查后重试";
            case 401:
                return MSG_SESSION_EXPIRED;
            case 403:
                return "没有权限执行此操作";
            case 404:
                return "请求的服务不存在，请检查账号服务地址";
            case 409:
                return "操作冲突，请刷新后重试";
            case 429:
                return "请求过于频繁，请稍后再试";
            case 500:
                return "账号服务器出错了，请稍后重试";
            case 503:
                return "账号服务暂不可用，请稍后重试";
            default:
                return code >= 500 ? "账号服务器出错了，请稍后重试" : "请求失败（HTTP " + code + "）";
        }
    }

    private static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        int total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > max) {
                throw new IOException("响应数据过大");
            }
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }
}
