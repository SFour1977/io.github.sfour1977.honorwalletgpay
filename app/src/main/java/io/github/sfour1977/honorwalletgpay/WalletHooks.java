package io.github.sfour1977.honorwalletgpay;

import android.app.Activity;
import android.content.Context;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 荣耀钱包进程里的注入逻辑。
 *
 * <p>和 MiPay 版的区别：MiPay 可以直接 hook 写死的 {@code DoubleClickActivity}；
 * 荣耀钱包的刷卡页类名没法从公开资料确认，所以这里 hook 的是 {@code android.app.Activity}
 * 的 onCreate/onResume（子类调 super 就会命中），再用 {@link ActivityProbe} 打分判断
 * 「这一页是不是刷卡页」。判断错了也不会崩，最多是不注入/多注入一个按钮。
 */
public final class WalletHooks {

    private static final String TAG = "honor_wallet_gpay_btn";

    private static volatile String sLastClass;
    private static volatile long sLastAt;

    private WalletHooks() {
    }

    public static void install(ClassLoader cl, String pkg) {
        DevLog.i("wallet: installing hooks for " + pkg
                + " (conf=" + (Conf.sourcePath().isEmpty() ? "default" : Conf.sourcePath()) + ")");

        Class<?> activity = XposedHelpers.findClassIfExists("android.app.Activity", cl);
        if (activity == null) {
            DevLog.e("wallet: android.app.Activity not found, abort");
            return;
        }
        XC_MethodHook generic = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object self = param.thisObject;
                if (self instanceof Activity) {
                    onActivity((Activity) self, param.method.getName());
                }
            }
        };
        try {
            XposedBridge.hookAllMethods(activity, "onCreate", generic);
            XposedBridge.hookAllMethods(activity, "onResume", generic);
            DevLog.i("wallet: Activity.onCreate/onResume hooked");
        } catch (Throwable t) {
            DevLog.e("wallet: generic hook failed", t);
        }

        // 白名单里的页面直接挂（即使它不调 super.onResume 也能命中）
        for (String pinned : ActivityProbe.pinnedList()) {
            Class<?> target = XposedHelpers.findClassIfExists(pinned, cl);
            if (target == null) {
                DevLog.i("wallet: pinned activity not found: " + pinned);
                continue;
            }
            try {
                XposedBridge.hookAllMethods(target, "onResume", generic);
                DevLog.i("wallet: pinned activity hooked: " + pinned);
            } catch (Throwable t) {
                DevLog.e("wallet: pinned hook failed: " + pinned, t);
            }
        }
        logCandidates();
    }

    /** 把钱包里所有 Activity 按「像不像刷卡页」打分写进日志，一次实机就能锁定类名。 */
    private static void logCandidates() {
        try {
            Context ctx = appContext();
            if (ctx == null) {
                DevLog.i("wallet: no app context yet, skip candidate list");
                return;
            }
            java.util.List<ActivityProbe.Entry> list = ActivityProbe.list(ctx);
            DevLog.i("wallet: " + list.size() + " activities in " + Conf.walletPackage());
            int shown = 0;
            for (ActivityProbe.Entry e : list) {
                if (shown++ >= 12) {
                    break;
                }
                DevLog.i("wallet:   [" + e.score + "] " + e.name
                        + (e.autoInject() ? "  <= inject" : ""));
            }
        } catch (Throwable t) {
            DevLog.e("wallet: candidate list failed", t);
        }
    }

    private static Context appContext() {
        try {
            Class<?> helper = Class.forName("de.robv.android.xposed.AndroidAppHelper");
            Object app = helper.getMethod("currentApplication").invoke(null);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void onActivity(Activity activity, String where) {
        try {
            String cls = activity.getClass().getName();
            if (!Conf.walletPackage().equals(activity.getPackageName())) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            if (cls.equals(sLastClass) && now - sLastAt < 500) {
                return;
            }
            sLastClass = cls;
            sLastAt = now;

            boolean inject = ActivityProbe.isPayScreen(cls);
            DevLog.i("wallet: " + where + " " + cls + " inject=" + inject);
            if (!inject) {
                return;
            }
            // 刷卡页亮着的时候，NFC 默认支付应用应该是荣耀钱包；如果还停在 Google 就切回来。
            // 读/写 Secure 设置要走 su，不能占主线程。
            final Context app = activity.getApplicationContext();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    NfcControl.restoreHonor(app);
                }
            }, "hwg-restore").start();
            injectButton(activity, cls);
        } catch (Throwable t) {
            DevLog.e("wallet: onActivity failed", t);
        }
    }

    private static void injectButton(final Activity activity, final String cls) {
        try {
            View decor = activity.getWindow() == null ? null
                    : activity.getWindow().getDecorView();
            if (!(decor instanceof ViewGroup)) {
                DevLog.e("wallet: decorView is not a ViewGroup, skip inject");
                return;
            }
            final ViewGroup root = (ViewGroup) decor;
            if (root.findViewWithTag(TAG) != null) {
                return;
            }
            final GpayButton button = new GpayButton(activity);
            button.setTag(TAG);

            float density = activity.getResources().getDisplayMetrics().density;
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.END);
            lp.bottomMargin = Math.round(Conf.getInt("button_margin_bottom_dp", 120) * density);
            lp.rightMargin = Math.round(Conf.getInt("button_margin_right_dp", 16) * density);

            button.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    // 防抖：解锁/拉起流程没结束前忽略连点
                    if (!v.isEnabled()) {
                        return;
                    }
                    setButtonBusy(v, true);
                    try {
                        onButtonClick(activity, v, cls);
                    } catch (Throwable t) {
                        DevLog.e("wallet: onButtonClick crashed", t);
                        setButtonBusy(v, false);
                    }
                }
            });
            button.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    // 诊断入口只在 debug=1 时存在，正式版长按无动作
                    if (!Conf.getBool("debug", false)) {
                        return false;
                    }
                    copyDiagnostics(activity, cls);
                    return true;
                }
            });

            button.setAlpha(0f);
            button.setScaleX(0.85f);
            button.setScaleY(0.85f);
            root.addView(button, lp);
            button.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(180)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
            DevLog.i("wallet: button injected into " + cls);
        } catch (Throwable t) {
            DevLog.e("wallet: inject failed", t);
        }
    }

    private static void onButtonClick(final Activity activity, final View button, String cls) {
        DevLog.i("wallet: button clicked on " + cls);
        final Context ctx = activity.getApplicationContext();

        // 开关「解锁后直接进入」：设置页可切换，钱包进程通过 provider 读
        final boolean unlockDirect = RootBridge.getUnlockDirect(ctx, true);
        if (UnlockHelper.isLocked(activity) && unlockDirect) {
            // 在「点按钮的这一页」请求解锁：MagicOS 会渲染成小浮层，验证通过后再跳 Wallet
            DevLog.i("wallet: locked -> unlock (" + UnlockHelper.describe(activity) + ")");
            if (UnlockHelper.requestUnlock(activity, new UnlockHelper.Callback() {
                @Override
                public void onUnlocked() {
                    switchAndLaunch(ctx, true, button);
                }

                @Override
                public void onFailed(String reason) {
                    // 系统拒绝（onDismissError）或接口异常：回退到「不解锁直接拉起」，不卡在点击那一步
                    DevLog.e("wallet: unlock failed (" + reason + "), fallback to direct launch");
                    if (Conf.getBool("debug", false)) {
                        WalletLauncher.toast(ctx, "解锁请求被拒绝，已直接拉起 Wallet");
                    }
                    switchAndLaunch(ctx, false, button);
                }

                @Override
                public void onCancelled() {
                    DevLog.i("wallet: unlock cancelled by user");
                    setButtonBusy(button, false);
                }
            })) {
                return;
            }
            DevLog.e("wallet: unlock request failed, launch directly");
        }
        switchAndLaunch(ctx, false, button);
    }

    /** 流程进行中把按钮置灰并禁用点击，结束后恢复（防连点重复弹解锁 / 重复起 su）。 */
    private static void setButtonBusy(final View button, final boolean busy) {
        if (button == null) {
            return;
        }
        button.post(new Runnable() {
            @Override
            public void run() {
                button.setEnabled(!busy);
                button.setAlpha(busy ? 0.6f : 1f);
            }
        });
    }

    private static void switchAndLaunch(final Context ctx, final boolean afterUnlock, final View button) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (afterUnlock) {
                        // 等 bouncer 收起来再起 Wallet，避免它被解锁动画挡住
                        try {
                            Thread.sleep(300);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    if (!WalletLauncher.installed(ctx)) {
                        WalletLauncher.toast(ctx, "未安装 Google Wallet");
                        return;
                    }
                    boolean nfc;
                    boolean launched;
                    if (NfcControl.tryDirectSet(ctx, Conf.GOOGLE_HCE)) {
                        // 直写成功（或当前已经是 Google）：只需拉起 Wallet
                        nfc = true;
                        launched = WalletLauncher.launchSync(ctx);
                    } else if (!Conf.useRoot()) {
                        DevLog.e("wallet: nfc direct write denied, root disabled");
                        nfc = false;
                        launched = WalletLauncher.launchSync(ctx);
                    } else {
                        // 一次 su 同时完成「切 NFC + 拉起 Wallet」，少起一个 root 进程
                        RootBridge.PayResult r = RootBridge.payAndLaunch(ctx);
                        nfc = r.nfcOk;
                        launched = r.launchOk;
                        if (nfc) {
                            NfcControl.markSwitched(ctx, Conf.GOOGLE_HCE);
                        }
                        DevLog.i("wallet: pay via root nfc=" + nfc + " launched=" + launched);
                        if (!launched) {
                            DevLog.e("wallet: root am start failed, try direct startActivity");
                            launched = WalletLauncher.direct(ctx);
                        }
                    }

                    if (Conf.getBool("debug", false)) {
                        WalletLauncher.toast(ctx, (nfc ? "NFC → Google ✓" : "NFC 切换失败 ✗") + "\n"
                                + (launched ? "已拉起 Google Wallet ✓" : "拉起 Wallet 失败 ✗"));
                    } else if (!nfc) {
                        WalletLauncher.toast(ctx, "NFC 未切换：给「荣耀钱包 GPay」授权 root 后重试");
                    } else if (!launched) {
                        WalletLauncher.toast(ctx, "打不开 Google Wallet");
                    }
                } catch (Throwable t) {
                    DevLog.e("wallet: switchAndLaunch failed", t);
                } finally {
                    setButtonBusy(button, false);
                }
            }
        }, "hwg-click").start();
    }

    /** 长按按钮：把「类名 + 当前 NFC 组件」复制到剪贴板，方便直接贴到聊天里。 */
    private static void copyDiagnostics(final Activity activity, final String cls) {
        final Context app = activity.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                // 读当前组件可能要 su，放后台
                final String text = "activity=" + cls + "\n"
                        + "nfc=" + NfcControl.current(app) + "\n"
                        + "honor=" + NfcControl.honorComponent(app) + "\n"
                        + "module=" + BuildInfo.VERSION_NAME;
                activity.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Object svc = activity.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (svc instanceof android.content.ClipboardManager) {
                                ((android.content.ClipboardManager) svc).setPrimaryClip(
                                        android.content.ClipData.newPlainText(
                                                "honor-wallet-gpay", text));
                            }
                            WalletLauncher.toast(activity, "已复制到剪贴板\n" + cls);
                        } catch (Throwable t) {
                            DevLog.e("copy failed", t);
                            WalletLauncher.toast(activity, text);
                        }
                    }
                });
            }
        }, "hwg-diag").start();
    }
}
