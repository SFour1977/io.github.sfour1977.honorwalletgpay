package io.github.sfour1977.honorwalletgpay;

import android.content.Context;
import android.content.SharedPreferences;

/** 模块自己的设置（信息页的开关写这里，钱包进程通过 ContentProvider 读）。 */
public final class Prefs {

    public static final String NAME = "settings";
    /** 开关：解锁后直接进入 */
    public static final String KEY_UNLOCK_DIRECT = "unlock_direct";

    private Prefs() {
    }

    public static boolean unlockDirect(Context ctx) {
        try {
            return ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
                    .getBoolean(KEY_UNLOCK_DIRECT, true);
        } catch (Throwable t) {
            return true;
        }
    }

    public static void setUnlockDirect(Context ctx, boolean value) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE);
            sp.edit().putBoolean(KEY_UNLOCK_DIRECT, value).apply();
        } catch (Throwable ignored) {
        }
    }
}
