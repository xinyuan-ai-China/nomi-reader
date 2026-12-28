package com.nomi.app;

import android.content.Context;

import java.util.Locale;

/**
 * 临时会员兑换码（本机一次性兑换，离线可用、不联网）。
 * 需要调整 / 新增兑换码时，直接修改下面的 CODES / DAYS 即可（不区分大小写，忽略首尾空格）。
 */
public final class RedeemCodes {

    /** 兑换码 → 可解锁 NOMI PRO 的天数。 */
    private static final String[] CODES = {
            "NOMI-YEAR-2026",
            "NOMI-MONTH-2026",
            "NOMI-TRIAL-7",
            "NOMI-VIP-60",
            "NOMI-VIP-66"
    };
    private static final int[] DAYS = {365, 30, 7, 365, 30};

    private RedeemCodes() {
    }

    public static int daysFor(String raw) {
        if (raw == null) {
            return -1;
        }
        String code = raw.trim().toUpperCase(Locale.ROOT);
        if (code.length() == 0) {
            return -1;
        }
        for (int i = 0; i < CODES.length; i++) {
            if (CODES[i].equals(code)) {
                return DAYS[i];
            }
        }
        return -1;
    }

    /** @return unlocked days (>0), -2 already used, -1 invalid/empty. */
    public static int redeem(Context c, String raw) {
        if (c == null) {
            return -1;
        }
        String code = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        int days = daysFor(code);
        if (days <= 0) {
            return -1;
        }
        android.content.SharedPreferences sp = c.getApplicationContext()
                .getSharedPreferences("nomi_ui", Context.MODE_PRIVATE);
        String used = sp.getString("redeem_used", "");
        for (String u : used.split(",")) {
            if (code.equals(u)) {
                return -2;
            }
        }
        String next = used.length() == 0 ? code : used + "," + code;
        sp.edit().putString("redeem_used", next).apply();
        return days;
    }
}
