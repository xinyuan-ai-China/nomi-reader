package com.nomi.app;

import android.app.Activity;
import android.content.Context;
import android.media.AudioManager;
import android.os.SystemClock;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * v0.9.3 声音保护与音量检测：
 * <ul>
 *   <li>系统声音保护：应用在前台时读取系统媒体音量，超过 60% 弹出一次提醒；回落到 60% 及以下后再次升高会重新提醒。</li>
 *   <li>本应用音频检测：只有在「设置 → 通用 → 平衡音量」开启时才检测（朗读 / 纯音乐 / 白噪声各层音量与合计输出），
 *       合计超过安全线时提醒，并把最近一次检测结果留给后续自动平衡音量功能使用；关闭开关后完全跳过检测，省电。</li>
 * </ul>
 * 检测由界面已有的轮询 tick 驱动并做了节流，不额外创建线程或定时器。
 */
public final class VolumeGuard {

    /** 系统媒体音量安全线（百分比）。 */
    public static final int SYSTEM_SAFE_PERCENT = 60;
    /** 本应用多个音频层「合计输出」的安全线（百分比，按各层 0..100 直接相加）。 */
    public static final int APP_SUM_SAFE_PERCENT = 160;

    private static boolean systemWarned = false;
    private static boolean appWarned = false;
    private static long lastCheckMs = 0L;
    private static long lastDetectMs = 0L;
    private static long lastDetectWallMs = 0L;
    private static String lastSummary = "";

    private VolumeGuard() {
    }

    /** 系统媒体音量 0..100（读取失败时返回 0）。 */
    public static int systemPercent(Context c) {
        if (c == null) {
            return 0;
        }
        try {
            AudioManager am = (AudioManager) c.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return 0;
            }
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (max <= 0) {
                return 0;
            }
            return Math.max(0, Math.min(100, Math.round(cur * 100f / max)));
        } catch (Throwable t) {
            return 0;
        }
    }

    public static boolean readingActive() {
        return PlaybackService.statePlaying || PlaybackService.statePreparing;
    }

    public static boolean musicActive() {
        return Ambience.musicPlaying() || Ambience.isMusicPaused();
    }

    public static boolean noiseActive() {
        return Ambience.noisePlaying();
    }

    public static boolean anyAudioActive() {
        return readingActive() || musicActive() || noiseActive();
    }

    /** 本应用正在发声的各层音量之和（0..300），只在需要时读取 Prefs，不开线程。 */
    public static int appSumPercent(Context c) {
        if (c == null) {
            return 0;
        }
        int sum = 0;
        if (readingActive()) {
            sum += Prefs.narrationVolume(c);
        }
        if (musicActive()) {
            sum += Prefs.musicVolume(c);
        }
        if (noiseActive()) {
            sum += Prefs.ambVolume(c);
        }
        return sum;
    }

    /** 检测节流入口：由 MainActivity / 播放页 / 音乐页已有的 500ms 轮询调用，本身不做重活。 */
    public static void check(Activity a) {
        if (a == null || a.isFinishing()) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        boolean balance = Prefs.balanceVolume(a);
        boolean active = anyAudioActive();
        // 系统音量安全提醒始终生效（只读取一个整数档位，开销极低）；有音频时检查更勤快一点
        long gap = active ? 1200L : 3000L;
        if (now - lastCheckMs < gap) {
            return;
        }
        lastCheckMs = now;

        int sys = systemPercent(a);
        if (sys > SYSTEM_SAFE_PERCENT) {
            if (!systemWarned && !PlaybackSheets.isShowing()) {
                systemWarned = true;
                showSystemWarning(a, sys, balance);
            }
        } else {
            systemWarned = false;
        }

        // 本应用音频检测：只有「平衡音量」开启才进行；关闭即完全不检测（省电）
        if (!balance) {
            appWarned = false;
            lastSummary = "";
            return;
        }
        if (now - lastDetectMs < 1500L) {
            return;
        }
        lastDetectMs = now;
        detectApp(a, sys);
    }

    private static void detectApp(final Activity a, int sys) {
        boolean read = readingActive();
        boolean music = musicActive();
        boolean noise = noiseActive();
        int narration = read ? Prefs.narrationVolume(a) : 0;
        int mus = music ? Prefs.musicVolume(a) : 0;
        int amb = noise ? Prefs.ambVolume(a) : 0;
        int sum = narration + mus + amb;
        String summary = "系统 " + sys + "% · 朗读 " + narration + "%" + (read ? "" : "（未播放）")
                + " · 纯音乐 " + mus + "%" + (music ? "" : "（未播放）")
                + " · 白噪声 " + amb + "%" + (noise ? "" : "（未播放）")
                + " · 本应用合计 " + sum + "%";
        lastSummary = summary;
        lastDetectWallMs = System.currentTimeMillis();
        if (sum > APP_SUM_SAFE_PERCENT) {
            if (!appWarned && !PlaybackSheets.isShowing()) {
                appWarned = true;
                showAppWarning(a, summary, sum);
            }
        } else {
            appWarned = false;
        }
    }

    /** 打开「平衡音量」开关时重置状态并立即检测一次。 */
    public static void onBalanceEnabled(Activity a) {
        appWarned = false;
        lastCheckMs = 0L;
        lastDetectMs = 0L;
        check(a);
    }

    /** 关闭「平衡音量」开关：清空检测缓存，不再检测本应用音频。 */
    public static void onBalanceDisabled() {
        appWarned = false;
        lastSummary = "";
        lastDetectMs = 0L;
        lastDetectWallMs = 0L;
    }

    /** 设置页「当前音频音量」右侧短标签。 */
    public static String compactLevels(Context c) {
        if (c == null || !Prefs.balanceVolume(c)) {
            return "未开启";
        }
        return "系统 " + systemPercent(c) + "% · 应用 " + appSumPercent(c) + "%";
    }

    /** 设置页「当前音频音量」详情弹层里的完整文本。 */
    public static String detailText(Context c) {
        if (c == null || !Prefs.balanceVolume(c)) {
            return "平衡音量未开启，不检测本应用音频音量（更省电）。\n\n开启后可查看系统媒体音量与朗读 / 纯音乐 / 白噪声各层音量，并作为后续自动平衡音量的基础。";
        }
        boolean read = readingActive();
        boolean music = musicActive();
        boolean noise = noiseActive();
        int sys = systemPercent(c);
        int narration = Prefs.narrationVolume(c);
        int mus = Prefs.musicVolume(c);
        int amb = Prefs.ambVolume(c);
        int sum = (read ? narration : 0) + (music ? mus : 0) + (noise ? amb : 0);
        StringBuilder sb = new StringBuilder();
        sb.append("系统媒体音量：").append(sys).append("%（安全线 ").append(SYSTEM_SAFE_PERCENT).append("%）\n");
        sb.append("朗读：").append(narration).append("%").append(read ? " · 播放中" : " · 未播放").append("\n");
        sb.append("纯音乐：").append(mus).append("%").append(music ? " · 播放中" : " · 未播放").append("\n");
        sb.append("白噪声：").append(amb).append("%").append(noise ? " · 播放中" : " · 未播放").append("\n");
        sb.append("本应用合计输出：").append(sum).append("%（提醒线 ").append(APP_SUM_SAFE_PERCENT).append("%）\n\n");
        sb.append("平衡音量开启时：随播放页轮询每 1.5 秒检测一次本应用各层音量，合计过高会弹出声音保护提醒，结果可用于后续自动平衡音量。\n");
        sb.append("关闭开关后不再检测本应用音频，节省电量。系统媒体音量超过 60% 的安全提醒不受此开关影响。");
        if (lastSummary.length() > 0 && lastDetectWallMs > 0L) {
            sb.append("\n\n最近一次检测：").append(lastSummary);
        }
        return sb.toString();
    }

    // ================================================================ 提醒弹层

    private static void showSystemWarning(final Activity a, final int sys, boolean balance) {
        if (a == null || a.isFinishing()) {
            return;
        }
        LinearLayout box = Ui.col(a);
        TextView big = Ui.tv(a, "系统媒体音量 " + sys + "%", 24, Ui.TEXT, true);
        big.setGravity(android.view.Gravity.CENTER);
        box.addView(big, Ui.lpMatchWrap());
        TextView line = Ui.tv(a, "已超过 " + SYSTEM_SAFE_PERCENT + "% 安全线", 12, Ui.WARN, true);
        line.setGravity(android.view.Gravity.CENTER);
        LinearLayout.LayoutParams llp = Ui.lpMatchWrap();
        llp.topMargin = Ui.dp(a, 4);
        box.addView(line, llp);
        TextView desc = Ui.tv(a, "长时间大音量听书或听音乐会损伤听力，也可能让声音失真。建议按音量减键，把系统媒体音量调到 " + SYSTEM_SAFE_PERCENT + "% 以下。", 12.5f, Ui.TEXT2, false);
        desc.setLineSpacing(Ui.dp(a, 3), 1.5f);
        LinearLayout.LayoutParams dlp = Ui.lpMatchWrap();
        dlp.topMargin = Ui.dp(a, 10);
        box.addView(desc, dlp);
        if (balance) {
            TextView app = Ui.tv(a, "本应用音频检测（平衡音量已开启）\n" + detailLines(a), 11.5f, Ui.TEXT3, false);
            app.setLineSpacing(Ui.dp(a, 2), 1.45f);
            LinearLayout.LayoutParams alp = Ui.lpMatchWrap();
            alp.topMargin = Ui.dp(a, 8);
            box.addView(app, alp);
        }
        TextView ok = Ui.primaryBtn(a, "知道了", 46);
        LinearLayout.LayoutParams olp = Ui.lpMatchWrap();
        olp.topMargin = Ui.dp(a, 14);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackSheets.dismissTracked();
            }
        });
        box.addView(ok, olp);
        PlaybackSheets.showPanel(a, "声音保护", box);
    }

    private static void showAppWarning(final Activity a, final String summary, int sum) {
        if (a == null || a.isFinishing()) {
            return;
        }
        LinearLayout box = Ui.col(a);
        TextView big = Ui.tv(a, "本应用合计音量 " + sum + "%", 22, Ui.TEXT, true);
        big.setGravity(android.view.Gravity.CENTER);
        box.addView(big, Ui.lpMatchWrap());
        TextView line = Ui.tv(a, "已超过 " + APP_SUM_SAFE_PERCENT + "% 建议线", 12, Ui.WARN, true);
        line.setGravity(android.view.Gravity.CENTER);
        LinearLayout.LayoutParams llp = Ui.lpMatchWrap();
        llp.topMargin = Ui.dp(a, 4);
        box.addView(line, llp);
        TextView desc = Ui.tv(a, "朗读、纯音乐、白噪声同时在播放，叠加后的音量偏高，容易盖过朗读或造成失真。建议到混音面板把其中一层或几层音量调低一些。", 12.5f, Ui.TEXT2, false);
        desc.setLineSpacing(Ui.dp(a, 3), 1.5f);
        LinearLayout.LayoutParams dlp = Ui.lpMatchWrap();
        dlp.topMargin = Ui.dp(a, 10);
        box.addView(desc, dlp);
        TextView info = Ui.tv(a, summary, 11.5f, Ui.TEXT3, false);
        info.setLineSpacing(Ui.dp(a, 2), 1.45f);
        LinearLayout.LayoutParams ilp = Ui.lpMatchWrap();
        ilp.topMargin = Ui.dp(a, 8);
        box.addView(info, ilp);
        TextView ok = Ui.primaryBtn(a, "知道了", 46);
        LinearLayout.LayoutParams olp = Ui.lpMatchWrap();
        olp.topMargin = Ui.dp(a, 14);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackSheets.dismissTracked();
            }
        });
        box.addView(ok, olp);
        PlaybackSheets.showPanel(a, "声音保护", box);
    }

    private static String detailLines(Context c) {
        boolean read = readingActive();
        boolean music = musicActive();
        boolean noise = noiseActive();
        int sum = (read ? Prefs.narrationVolume(c) : 0) + (music ? Prefs.musicVolume(c) : 0) + (noise ? Prefs.ambVolume(c) : 0);
        return "朗读 " + (read ? Prefs.narrationVolume(c) + "%" : "未播放")
                + " · 纯音乐 " + (music ? Prefs.musicVolume(c) + "%" : "未播放")
                + " · 白噪声 " + (noise ? Prefs.ambVolume(c) + "%" : "未播放")
                + " · 合计 " + sum + "%";
    }
}
