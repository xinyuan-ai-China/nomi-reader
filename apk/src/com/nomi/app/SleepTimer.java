package com.nomi.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.Locale;

/** One global sleep timer based on elapsedRealtime (keeps counting while the phone is asleep).
 *  Fires PlaybackService.timerFired(app). */
public final class SleepTimer {

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());

    private static long endAt = 0L;
    private static String label = "";
    private static Runnable pending;

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            if (endAt <= 0L) {
                return;
            }
            if (SystemClock.elapsedRealtime() >= endAt) {
                Runnable r = pending;
                endAt = 0L;
                label = "";
                pending = null;
                if (r != null) {
                    r.run();
                }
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
        endAt = SystemClock.elapsedRealtime() + ms;
        label = labelText == null ? "" : labelText;
        pending = new Runnable() {
            @Override
            public void run() {
                PlaybackService.timerFired(app);
            }
        };
        HANDLER.postDelayed(TICK, 200);
    }

    public static void cancel() {
        endAt = 0L;
        label = "";
        pending = null;
        HANDLER.removeCallbacks(TICK);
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
}
