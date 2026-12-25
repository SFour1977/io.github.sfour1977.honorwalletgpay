package io.github.sfour1977.honorwalletgpay;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

/**
 * 模块自己的「root 通道」。
 *
 * <p>hook 跑在荣耀钱包进程里，但 root 只授予模块自己的 uid（而不是整个钱包），
 * 所以需要 root 的动作（am start / settings put）都转到这里执行。钱包进程通过
 * {@code content://io.github.sfour1977.honorwalletgpay.root} 调进来，调用方 uid 必须属于荣耀钱包。
 */
public class RootCommandProvider extends ContentProvider {

    public static final String METHOD_LAUNCH = "launch_wallet";
    public static final String METHOD_SET_NFC = "set_nfc";
    public static final String METHOD_GET_NFC = "get_nfc";
    public static final String METHOD_GET_SETTINGS = "get_settings";
    public static final String METHOD_STATE = "state";
    public static final String METHOD_PAY = "pay";
    public static final String KEY_SUCCESS = "success";
    public static final String KEY_OUTPUT = "output";
    public static final String KEY_UNLOCK_DIRECT = "unlock_direct";
    public static final String KEY_NFC_OK = "nfc_ok";
    public static final String KEY_LAUNCH_OK = "launch_ok";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        checkCaller();
        if (METHOD_LAUNCH.equals(method)) {
            return launchWallet();
        }
        if (METHOD_SET_NFC.equals(method)) {
            return setNfc(arg);
        }
        if (METHOD_GET_NFC.equals(method)) {
            return getNfc();
        }
        if (METHOD_GET_SETTINGS.equals(method)) {
            return settings();
        }
        if (METHOD_STATE.equals(method)) {
            return state();
        }
        if (METHOD_PAY.equals(method)) {
            return pay();
        }
        return null;
    }

    private Bundle launchWallet() {
        Shell.Result r = Shell.su(launchCommand());
        DevLog.i("am start: " + r);
        return reply(r.ok, r.output + (r.ok ? "" : " (exit=" + r.code + ")"));
    }

    private Bundle setNfc(String component) {
        if (!isComponent(component)) {
            return reply(false, "invalid component: " + component);
        }
        Shell.Result r = Shell.su(nfcCommand(component));
        DevLog.i("settings put: " + r);
        return reply(r.ok, r.output);
    }

    /**
     * 点击热路径：一次 su 里完成「切 NFC + 拉起 Wallet」，省掉一次 root 进程启动。
     * 两条命令各自把退出码打成标记行（printf 保证独占一行），方便分别判断成败。
     */
    private Bundle pay() {
        String script = nfcCommand(Conf.GOOGLE_HCE)
                + "; __hwg_nfc=$?; printf '\\n__HWG_NFC__=%d\\n' \"$__hwg_nfc\"; "
                + launchCommand()
                + "; __hwg_launch=$?; printf '\\n__HWG_LAUNCH__=%d\\n' \"$__hwg_launch\"";
        Shell.Result r = Shell.su(script);
        DevLog.i("pay flow: " + r);
        boolean nfcOk = exitCode(r.output, "__HWG_NFC__=") == 0;
        boolean launchOk = exitCode(r.output, "__HWG_LAUNCH__=") == 0;
        Bundle b = reply(nfcOk && launchOk, r.output);
        b.putBoolean(KEY_NFC_OK, nfcOk);
        b.putBoolean(KEY_LAUNCH_OK, launchOk);
        return b;
    }

    private static String nfcCommand(String component) {
        return "settings --user current put secure "
                + Conf.KEY_NFC_PAYMENT + " '" + component + "'";
    }

    private static String launchCommand() {
        return "/system/bin/am start --user current"
                + " -f 0x" + Integer.toHexString(Conf.GW_QUICKDRAW_FLAGS)
                + " -a " + Conf.GW_QUICKDRAW_ACTION
                + " -n " + Conf.gatewayPackage() + "/" + Conf.GW_QUICKDRAW_ACTIVITY;
    }

    /** NFC 组件名只接受「包名/服务名」形态，拒绝引号等字符，避免拼进 shell 命令时出问题。 */
    private static boolean isComponent(String component) {
        return component != null
                && component.matches("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+");
    }

    /** 从命令输出里找标记后面的数字退出码；找不到返回 -1。 */
    private static int exitCode(String output, String marker) {
        if (output == null) {
            return -1;
        }
        int i = output.lastIndexOf(marker);
        if (i < 0) {
            return -1;
        }
        int j = i + marker.length();
        int end = j;
        while (end < output.length() && Character.isDigit(output.charAt(end))) {
            end++;
        }
        if (end == j) {
            return -1;
        }
        try {
            return Integer.parseInt(output.substring(j, end));
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 钱包进程没有读取 nfc_payment_default_component 的权限（实机报 SecurityException），
     * 所以「抓当前默认支付组件」这一步也得由模块 uid 以 root 身份代读。
     */
    private Bundle getNfc() {
        Shell.Result r = Shell.su("settings --user current get secure " + Conf.KEY_NFC_PAYMENT);
        DevLog.i("settings get: " + r);
        return reply(r.ok, r.output);
    }

    private Bundle state() {
        Context ctx = getContext();
        String nfc = ctx == null ? "" : NfcControl.current(ctx);
        return reply(true, "nfc=" + nfc + " conf=" + Conf.sourcePath());
    }

    /** 把模块设置（信息页的开关）交给钱包进程。 */
    private Bundle settings() {
        Context ctx = getContext();
        boolean unlockDirect = ctx == null || Prefs.unlockDirect(ctx);
        Bundle b = new Bundle();
        b.putBoolean(KEY_SUCCESS, true);
        b.putBoolean(KEY_UNLOCK_DIRECT, unlockDirect);
        return b;
    }

    private static Bundle reply(boolean ok, String output) {
        Bundle b = new Bundle();
        b.putBoolean(KEY_SUCCESS, ok);
        b.putString(KEY_OUTPUT, output == null ? "" : output);
        return b;
    }

    private void checkCaller() {
        int uid = Binder.getCallingUid();
        if (uid == Process.myUid()) {
            return;
        }
        Context ctx = getContext();
        PackageManager pm = ctx == null ? null : ctx.getPackageManager();
        String[] pkgs = pm == null ? null : pm.getPackagesForUid(uid);
        if (pkgs != null) {
            for (String p : pkgs) {
                if (Conf.walletPackage().equals(p) || Conf.MODULE_PKG.equals(p)) {
                    return;
                }
            }
        }
        throw new SecurityException("untrusted caller uid=" + uid);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
