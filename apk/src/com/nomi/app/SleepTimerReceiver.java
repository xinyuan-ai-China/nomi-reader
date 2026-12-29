package com.nomi.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Receives the sleep-timer alarm so it fires even in Doze / with the screen off. */
public final class SleepTimerReceiver extends BroadcastReceiver {

    public static final String ACTION_TIMER_ALARM = "com.nomi.app.action.SLEEP_TIMER_ALARM";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) {
            return;
        }
        SleepTimer.onAlarm(context.getApplicationContext());
    }
}
