package com.nomi.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 开屏广告状态机（§5.0）：LAUNCH → BRAND → AD_DECISION → (AD_SHOW | FALLBACK) → HOME。
 *
 * <p>本仓库不内置任何第三方广告 SDK：{@link Provider} 为空实现（永远无填充），所以默认始终走
 * FALLBACK。后续接入广告平台时只需实现 Provider，并保持本类的时序 / 频控 / 隐私前置 / 埋点约束：
 * 未同意隐私政策前不请求；Kill Switch 关闭即回品牌闪屏；超时 1500ms 不等待；每天 ≤ 2 次、
 * 连续两次会话不连续展示、热启动不展示；播放中不弹广告。</p>
 */
public final class AdManager {

    public interface Provider {
        /** 在主线程调用，返回素材；无填充返回 null。不得阻塞主线程。 */
        void load(Activity a, Callback cb);
    }

    public interface Callback {
        void onResult(AdCreative creative, String error);
    }

    public static final class AdCreative {
        public String advertiser = "";
        public String title = "";
        /** 9:16 素材的本地文件路径或 http(s) 地址；为空视为失败。 */
        public String asset = "";
        public String clickUrl = "";
        public int durationSec = 5;
    }

    public interface Decision {
        void onDecision(boolean show, AdCreative creative);
    }

    private static final String NAME = "nomi_ad";
    private static final int CONFIG_TIMEOUT_DEFAULT = 1500;
    private static final int FREQ_CAP_DEFAULT = 2;
    private static final String[] EVENTS = {
            "ad_request", "ad_fill", "ad_impression", "ad_skip", "ad_click", "ad_error", "ad_timeout"
    };

    private static volatile Provider provider = null;
    private static long lastSessionShownAt = 0L;

    private AdManager() {
    }

    /** 接入广告平台时注入；默认无 Provider = 永远无填充。 */
    public static void setProvider(Provider p) {
        provider = p;
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    // ---------------------------------------------------------------- remote config (Kill Switch / timeout / cap)
    // 远端配置由 UpdateChecker / 自托管服务下发到本地缓存；这里读取带默认值。
    // 键：ad_kill_switch(默认 true=关闭), ad_timeout_ms(1500), ad_freq_cap(2)。

    public static boolean killSwitch(Context c) {
        return sp(c).getBoolean("ad_kill_switch", true);
    }

    public static void setKillSwitch(Context c, boolean off) {
        sp(c).edit().putBoolean("ad_kill_switch", off).apply();
    }

    public static int timeoutMs(Context c) {
        return Math.max(300, Math.min(1500, sp(c).getInt("ad_timeout_ms", CONFIG_TIMEOUT_DEFAULT)));
    }

    public static int freqCap(Context c) {
        return Math.max(0, Math.min(2, sp(c).getInt("ad_freq_cap", FREQ_CAP_DEFAULT)));
    }

    public static void applyRemoteConfig(JSONObject o) {
        // placeholder for remote config merge (no-op when no remote)
    }

    // ---------------------------------------------------------------- frequency capping

    private static String dayKey() {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
    }

    private static int shownToday(Context c) {
        SharedPreferences p = sp(c);
        return dayKey().equals(p.getString("ad_day", "")) ? p.getInt("ad_count", 0) : 0;
    }

    private static boolean capped(Context c) {
        if (shownToday(c) >= freqCap(c)) {
            return true;
        }
        // 连续两次会话不连续展示：上次启动展示过，这次不展示
        return sp(c).getBoolean("ad_last_session_shown", false);
    }

    public static void noteSessionStart(Context c) {
        // 每次冷启动调用一次；把上一次会话的展示标记滚动为「上次是否连续」
        SharedPreferences p = sp(c);
        boolean last = p.getBoolean("ad_session_shown", false);
        p.edit().putBoolean("ad_last_session_shown", last).putBoolean("ad_session_shown", false).apply();
    }

    private static void markShown(Context c) {
        SharedPreferences p = sp(c);
        int count = dayKey().equals(p.getString("ad_day", "")) ? p.getInt("ad_count", 0) : 0;
        p.edit().putString("ad_day", dayKey()).putInt("ad_count", count + 1)
                .putBoolean("ad_session_shown", true).apply();
    }

    // ---------------------------------------------------------------- tracking

    public static void track(Context c, String event, String detail) {
        try {
            File f = new File(c.getFilesDir(), "ad_events.log");
            String line = System.currentTimeMillis() + "\t" + event + "\t" + (detail == null ? "" : detail) + "\n";
            FileOutputStream out = new FileOutputStream(f, true);
            out.write(line.getBytes(Charset.forName("UTF-8")));
            out.close();
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- decision

    /**
     * Called at T+900ms (after brand splash). Resolves with a decision no later than timeoutMs.
     * Guarantees exactly one callback.
     */
    public static void decide(final Activity a, final Decision cb) {
        final Context app = a.getApplicationContext();
        if (!UiPrivacy.accepted(app)) {
            cb.onDecision(false, null);
            return;
        }
        if (killSwitch(app) || capped(app)) {
            cb.onDecision(false, null);
            return;
        }
        final Provider p = provider;
        if (p == null) {
            cb.onDecision(false, null);
            return;
        }
        final boolean[] done = {false};
        final long start = SystemClock.uptimeMillis();
        track(app, "ad_request", "");
        final Runnable timeout = new Runnable() {
            @Override
            public void run() {
                if (!done[0]) {
                    done[0] = true;
                    track(app, "ad_timeout", "");
                    cb.onDecision(false, null);
                }
            }
        };
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        h.postDelayed(timeout, timeoutMs(app));
        try {
            p.load(a, new Callback() {
                @Override
                public void onResult(final AdCreative creative, String error) {
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            if (done[0]) {
                                return;
                            }
                            done[0] = true;
                            h.removeCallbacks(timeout);
                            if (creative == null || creative.asset == null || creative.asset.length() == 0) {
                                track(app, "ad_error", creative == null ? "no_fill" : "bad_asset");
                                cb.onDecision(false, null);
                            } else {
                                track(app, "ad_fill", creative.advertiser);
                                markShown(app);
                                cb.onDecision(SystemClock.uptimeMillis() - start <= timeoutMs(app), creative);
                            }
                        }
                    });
                }
            });
        } catch (Throwable t) {
            if (!done[0]) {
                done[0] = true;
                h.removeCallbacks(timeout);
                track(app, "ad_error", String.valueOf(t.getMessage()));
                cb.onDecision(false, null);
            }
        }
    }
}
