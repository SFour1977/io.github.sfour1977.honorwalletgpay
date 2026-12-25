package io.github.sfour1977.honorwalletgpay;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

/**
 * 钱包进程 → 模块进程的 root 通道。
 *
 * <p>实机反馈：钱包进程读 {@code nfc_payment_default_component} 会抛 SecurityException，
 * 写更不可能。所以「读/写默认支付组件」和「am start」一样，都转给模块自己的 uid 以 root 执行，
 * 而不是让荣耀钱包（系统应用）去申请 root。
 */
public final class RootBridge {

    private RootBridge() {
    }

    public static Bundle call(Context ctx, String method, String arg) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            return cr.call(Uri.parse("content://" + Conf.AUTHORITY), method, arg, null);
        } catch (Throwable t) {
            DevLog.e("root bridge call failed: " + method, t);
            return null;
        }
    }

    /** 读当前默认 NFC 支付组件（模块 uid + root）。 */
    public static String getNfc(Context ctx) {
        Bundle b = call(ctx, RootCommandProvider.METHOD_GET_NFC, null);
        if (b == null) {
            return null;
        }
        String out = b.getString(RootCommandProvider.KEY_OUTPUT);
        return out == null ? null : out.trim();
    }

    public static boolean setNfc(Context ctx, String component) {
        Bundle b = call(ctx, RootCommandProvider.METHOD_SET_NFC, component);
        return b != null && b.getBoolean(RootCommandProvider.KEY_SUCCESS);
    }

    public static boolean launchWallet(Context ctx) {
        Bundle b = call(ctx, RootCommandProvider.METHOD_LAUNCH, null);
        return b != null && b.getBoolean(RootCommandProvider.KEY_SUCCESS);
    }

    /** 一次 root 调用同时完成「切 NFC 到 Google + 拉起 Google Wallet」的结果。 */
    public static final class PayResult {
        public final boolean nfcOk;
        public final boolean launchOk;
        public final String output;

        PayResult(boolean nfcOk, boolean launchOk, String output) {
            this.nfcOk = nfcOk;
            this.launchOk = launchOk;
            this.output = output == null ? "" : output;
        }
    }

    /**
     * 点击热路径：一次 su 里跑完 settings put + am start（模块进程代跑），
     * 比分别调 setNfc / launchWallet 少起一个 root 进程。
     */
    public static PayResult payAndLaunch(Context ctx) {
        Bundle b = call(ctx, RootCommandProvider.METHOD_PAY, null);
        if (b == null) {
            return new PayResult(false, false, "provider call failed");
        }
        return new PayResult(
                b.getBoolean(RootCommandProvider.KEY_NFC_OK, false),
                b.getBoolean(RootCommandProvider.KEY_LAUNCH_OK, false),
                b.getString(RootCommandProvider.KEY_OUTPUT));
    }

    /** 读模块设置里的「解锁后直接进入」开关。 */
    public static boolean getUnlockDirect(Context ctx, boolean def) {
        Bundle b = call(ctx, RootCommandProvider.METHOD_GET_SETTINGS, null);
        if (b == null || !b.containsKey(RootCommandProvider.KEY_UNLOCK_DIRECT)) {
            return def;
        }
        return b.getBoolean(RootCommandProvider.KEY_UNLOCK_DIRECT, def);
    }
}
