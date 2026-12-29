package com.nomi.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.Locale;

/**
 * One global sleep timer based on elapsedRealtime (keeps counting while the phone is asleep).
 * v1.1.0: also backed by an AlarmManager {@code setAndAllowWhileIdle} alarm so it still fires after
 * deep Doze / screen-off, and the deadline is persisted so a process restart does not lose it.
 * Fires PlaybackService.timerFired(app).
 */
public final class SleepTimer {

    private static final String TAG = "NomiSleepTimer";
    private static final int REQ_ALARM = 4201;
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());

    private static long endAt = 0L;
    private static String label = "";
    private static Runnable pending;
    /** Context used when the timer is restored from prefs after the process was recreated. */
    private static Context lastApp;

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            if (endAt <= 0L) {
                return;
            }
            if (SystemClock.elapsedRealtime() >= endAt) {
                fire();
            } else {
                HANDLER.postDelayed(this, 250);
            }
        }
    };

    private SleepTimer() {
    }

    public static void set(final Context c, long ms, String labelText) {
        cancel();
        if (c == null || ms <= 0) {
            return;
        }
        final Context app = c.getApplicationContext();
        lastApp = app;
        endAt = SystemClock.elapsedRealtime() + ms;
        label = labelText == null ? "" : labelText;
        pending = new Runnable() {
            @Override
            public void run() {
                PlaybackService.timerFired(app);
            }
        };
        try {
            Prefs.setSleepTimerState(app, endAt, label);
        } catch (Throwable ignored) {
        }
        scheduleAlarm(app, endAt);
        HANDLER.postDelayed(TICK, 200);
    }

    public static void cancel() {
        endAt = 0L;
        label = "";
        pending = null;
        HANDLER.removeCallbacks(TICK);
        try {
            if (lastApp != null) {
                Prefs.setSleepTimerState(lastApp, 0L, "");
                AlarmManager am = (AlarmManager) lastApp.getSystemService(Context.ALARM_SERVICE);
                if (am != null) {
                    PendingIntent pi = alarmIntent(lastApp);
                    if (pi != null) {
                        am.cancel(pi);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean active() {
        return endAt > 0L;
    }

    public static long remainingMs() {
        return endAt > 0L ? Math.max(0L, endAt - SystemClock.elapsedRealtime()) : 0L;
    }

    public static String label() {
        return label;
    }

    /** mm:ss or h:mm:ss. */
    public static String format(long ms) {
        long total = Math.max(0L, ms / 1000L);
        long h = total / 3600L;
        long m = (total % 3600L) / 60L;
        long s = total % 60L;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    private static PendingIntent alarmIntent(Context app) {
        Intent i = new Intent(app, SleepTimerReceiver.class);
        i.setAction(SleepTimerReceiver.ACTION_TIMER_ALARM);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        try {
            return PendingIntent.getBroadcast(app, REQ_ALARM, i, flags);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void scheduleAlarm(Context app, long triggerElapsed) {
        try {
            AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            PendingIntent pi = alarmIntent(app);
            if (pi == null) {
                return;
            }
            try {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pi);
            } catch (Throwable t) {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pi);
            }
        } catch (Throwable t) {
            Log.w(TAG, "alarm schedule failed", t);
        }
    }

    /** Called from {@link SleepTimerReceiver} even when the process was not alive. */
    static void onAlarm(Context c) {
        if (c == null) {
            return;
        }
        final Context app = c.getApplicationContext();
        lastApp = app;
        if (endAt <= 0L) {
            long saved = Prefs.sleepTimerEnd(app);
            if (saved > 0L) {
                endAt = saved;
                label = Prefs.sleepTimerLabel(app);
                if (pending == null) {
                    pending = new Runnable() {
                        @Override
                        public void run() {
                            PlaybackService.timerFired(app);
                        }
                    };
                }
            }
        }
        if (endAt <= 0L) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now + 500L >= endAt) {
            fire();
        } else {
            // Some ROMs deliver inexact alarms early: keep the remaining part scheduled.
            scheduleAlarm(app, endAt);
        }
    }

    private static void fire() {
        final Runnable r = pending;
        final Context app = lastApp;
        endAt = 0L;
        label = "";
        pending = null;
        HANDLER.removeCallbacks(TICK);
        if (app != null) {
            Prefs.setSleepTimerState(app, 0L, "");
            try {
                AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
                if (am != null) {
                    PendingIntent pi = alarmIntent(app);
                    if (pi != null) {
                        am.cancel(pi);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (r != null) {
            r.run();
        } else if (app != null) {
            PlaybackService.timerFired(app);
        }
    }
}
