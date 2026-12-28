package com.nomi.app;

import android.content.Context;
import android.content.SharedPreferences;

/** 隐私政策同意状态（首次启动广告与统计的前置条件，§5.0）。 */
public final class UiPrivacy {
    private UiPrivacy() {
    }

    public static boolean accepted(Context c) {
        SharedPreferences sp = c.getApplicationContext().getSharedPreferences(Ui.PREFS, Context.MODE_PRIVATE);
        return sp.getBoolean(Ui.KEY_PRIVACY, false);
    }

    public static void setAccepted(Context c, boolean v) {
        c.getApplicationContext().getSharedPreferences(Ui.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(Ui.KEY_PRIVACY, v).apply();
    }
}
