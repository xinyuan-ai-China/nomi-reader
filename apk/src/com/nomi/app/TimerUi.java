package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.WeakHashMap;

/**
 * Glue between the sleep timer broadcast (sent by PlaybackService) and a foreground activity:
 *  - stop mode: ask whether to restart the timer (and resume the last book);
 *  - exit mode: close the activity / app.
 * Call {@link #onResume(Activity)} from Activity.onResume() and {@link #onPause(Activity)} from onPause().
 */
public final class TimerUi {

    private static final WeakHashMap<Activity, BroadcastReceiver> RECEIVERS = new WeakHashMap<>();

    private TimerUi() {
    }

    public static void onResume(final Activity a) {
        if (a == null) {
            return;
        }
        if (Prefs.timerExitPending(a)) {
            Prefs.setTimerExitPending(a, false);
            finishQuietly(a);
            return;
        }
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getAction() == null) {
                    return;
                }
                String act = intent.getAction();
                if (PlaybackService.ACTION_TIMER_EXIT.equals(act)) {
                    Prefs.setTimerExitPending(a, false);
                    finishQuietly(a);
                } else if (PlaybackService.ACTION_TIMER_STOPPED.equals(act)) {
                    Prefs.setPendingRepeat(a, false);
                    askRepeat(a);
                }
            }
        };
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(PlaybackService.ACTION_TIMER_STOPPED);
            f.addAction(PlaybackService.ACTION_TIMER_EXIT);
            if (Build.VERSION.SDK_INT >= 33) {
                a.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                a.registerReceiver(r, f);
            }
            RECEIVERS.put(a, r);
        } catch (Throwable ignored) {
        }
        if (Prefs.pendingRepeat(a)) {
            Prefs.setPendingRepeat(a, false);
            askRepeat(a);
        }
    }

    public static void onPause(Activity a) {
        if (a == null) {
            return;
        }
        BroadcastReceiver r = RECEIVERS.remove(a);
        if (r != null) {
            try {
                a.unregisterReceiver(r);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void finishQuietly(Activity a) {
        try {
            if (!a.isFinishing()) {
                a.finish();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void askRepeat(final Activity a) {
        if (a == null || a.isFinishing()) {
            return;
        }
        final int minutes = Prefs.timerLastMinutes(a);
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        TextView msg = Ui.tv(a, "晚安，已为你停止播放。\n要重新计时 " + minutes + " 分钟并继续听吗？", 14, Ui.TEXT_SOFT, false);
        msg.setLineSpacing(Ui.dp(a, 4), 1.3f);
        box.addView(msg);
        TextView again = Ui.primaryBtn(a, "重新计时 " + minutes + " 分钟");
        again.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                SleepTimer.set(a, minutes * 60000L, minutes + " 分钟后");
                Ui.toast(a, "已重新计时 " + minutes + " 分钟");
                String bid = Prefs.lastBookId(a);
                if (bid != null && bid.length() > 0 && Library.get(a, bid) != null) {
                    PlaybackService.play(a, bid, Prefs.lastPlayChapter(a), Prefs.lastPlayMode(a), Prefs.lastPlaySeg(a));
                }
            }
        });
        TextView no = Ui.ghostBtn(a, "不用了");
        no.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
            }
        });
        box.addView(Ui.sheetActions(a, no, again));
        try {
            holder[0] = Ui.bottomSheet(a, "睡眠定时已到", box);
        } catch (Throwable ignored) {
        }
    }
}
