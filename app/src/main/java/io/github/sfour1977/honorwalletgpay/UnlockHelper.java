package io.github.sfour1977.honorwalletgpay;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.biometrics.BiometricManager;

/**
 * 锁屏解锁：点按钮时如果设备还锁着，先让用户真的解锁（指纹/人脸/密码都行），
 * 解锁成功后再拉起 Google Wallet。
 *
 * <p>为什么不自己弹 BiometricPrompt：App 级生物识别只授权给 App，不会把设备解锁，
 * 付款仍然过不了 NFC 的「需解锁」那一关。走 keyguard 的 requestDismissKeyguard 才是真解锁。
 *
 * <p>关于「人脸优先」：系统 bouncer 用哪种生物识别由 ROM 和录入情况决定，App 无法指定。
 * 这里能做的是**按硬件能力给出提示文案**（都支持时提示人脸优先），并把探测结果写进日志/信息页。
 */
public final class UnlockHelper {

    public interface Callback {
        /** 解锁成功（或本来就没锁）：可以继续拉起 Wallet。 */
        void onUnlocked();

        /** 系统拒绝（onDismissError）或解锁请求本身异常：调用方应回退到「不解锁直接拉起」。 */
        void onFailed(String reason);

        /** 用户在 bouncer 上取消：不做跳转，调用方只需复位按钮。 */
        void onCancelled();
    }

    private UnlockHelper() {
    }

    public static boolean isLocked(Context ctx) {
        try {
            KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isDeviceLocked();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasFingerprint(Context ctx) {
        try {
            return ctx.getPackageManager().hasSystemFeature(PackageManager.FEATURE_FINGERPRINT);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasFace(Context ctx) {
        try {
            return ctx.getPackageManager()
                    .hasSystemFeature("android.hardware.biometrics.face");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 有没有录入可用的生物识别（人脸或指纹都算）。 */
    public static boolean canBiometric(Context ctx) {
        return status(ctx) == BiometricManager.BIOMETRIC_SUCCESS;
    }

    /** -2 表示读不到（多半是缺 USE_BIOMETRIC 权限），其余为 BiometricManager 的错误码。 */
    private static int status(Context ctx) {
        try {
            BiometricManager bm =
                    (BiometricManager) ctx.getSystemService(Context.BIOMETRIC_SERVICE);
            if (bm == null) {
                return BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE;
            }
            return bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK);
        } catch (Throwable t) {
            DevLog.i("biometric status: " + t.getClass().getSimpleName());
            return -2;
        }
    }

    /** 信息页/日志用：当前设备具备哪种解锁方式。 */
    public static String describe(Context ctx) {
        boolean face = hasFace(ctx);
        boolean finger = hasFingerprint(ctx);
        StringBuilder sb = new StringBuilder();
        if (face) {
            sb.append("人脸");
        }
        if (finger) {
            if (sb.length() > 0) {
                sb.append(" + ");
            }
            sb.append("指纹");
        }
        if (sb.length() == 0) {
            sb.append("仅密码/图案");
        }

        int code = status(ctx);
        if (code == BiometricManager.BIOMETRIC_SUCCESS) {
            sb.append("（已录入）");
        } else if (code == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) {
            sb.append("（未录入生物识别，会用密码）");
        } else if (code == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE) {
            sb.append("（无生物识别硬件）");
        } else if (code == BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE) {
            sb.append("（传感器暂不可用）");
        } else if (code == -2) {
            sb.append("（读不到录入状态）");
        } else {
            sb.append("（状态未知 code=").append(code).append("）");
        }
        return sb.toString();
    }

    /**
     * 请求系统解锁（bouncer：指纹/人脸/密码都由系统提供）。
     *
     * @return false 表示这次没法请求（调用方应回退到「不解锁直接起」的老逻辑）
     */
    public static boolean requestUnlock(final Activity activity, final Callback cb) {
        try {
            KeyguardManager km =
                    (KeyguardManager) activity.getSystemService(Context.KEYGUARD_SERVICE);
            if (km == null) {
                return false;
            }
            if (!km.isDeviceLocked()) {
                cb.onUnlocked();
                return true;
            }
            km.requestDismissKeyguard(activity,
                    new KeyguardManager.KeyguardDismissCallback() {
                        @Override
                        public void onDismissError() {
                            DevLog.e("unlock: onDismissError");
                            cb.onFailed("onDismissError");
                        }

                        @Override
                        public void onDismissSucceeded() {
                            DevLog.i("unlock: onDismissSucceeded");
                            cb.onUnlocked();
                        }

                        @Override
                        public void onDismissCancelled() {
                            DevLog.i("unlock: cancelled by user");
                            cb.onCancelled();
                        }
                    });
            return true;
        } catch (Throwable t) {
            DevLog.e("unlock: requestDismissKeyguard failed", t);
            return false;
        }
    }
}
