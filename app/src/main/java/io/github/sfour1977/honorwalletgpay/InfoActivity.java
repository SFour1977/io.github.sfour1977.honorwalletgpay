package io.github.sfour1977.honorwalletgpay;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.List;

/**
 * 模块设置页。
 *
 * <p>正式版这里只有两件事：一个「解锁后直接进入」开关，和底部的刷新 / 复制诊断。
 * 原来那一大段可滚动诊断信息已经删掉（需要时用「复制诊断报告」拿全文）。
 */
public final class InfoActivity extends Activity {

    private LinearLayout column;
    private LinearLayout root;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        ScrollView scroll = new ScrollView(this);
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        column.setPadding(pad, pad, pad, pad);
        scroll.addView(column);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(buildButtonBar());
        setContentView(root);
        render();
    }

    private void render() {
        column.removeAllViews();

        addTitle("荣耀钱包 · GPay 快捷按钮");

        TextView author = new TextView(this);
        author.setText("作者：" + BuildInfo.AUTHOR);
        author.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        author.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        author.setPadding(0, 0, 0, dp(10));
        column.addView(author);

        TextView version = new TextView(this);
        version.setText("模块版本 v" + BuildInfo.VERSION_NAME + "（" + BuildInfo.VERSION_CODE + "）");
        version.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        version.setPadding(0, 0, 0, dp(24));
        column.addView(version);

        final Switch toggle = new Switch(this);
        toggle.setText("解锁后直接进入");
        toggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        toggle.setChecked(Prefs.unlockDirect(this));
        toggle.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                Prefs.setUnlockDirect(InfoActivity.this, isChecked);
                WalletLauncher.toast(InfoActivity.this,
                        isChecked ? "已开启：解锁后直接进入" : "已关闭：解锁后需滑动进入");
                DevLog.i("settings: unlock_direct=" + isChecked);
            }
        });
        column.addView(toggle);

        TextView note = new TextView(this);
        note.setText("开启时，人脸识别成功直接跳转并进入。\n"
                + "未开启时，点击打开钱包会返回锁屏页，需滑动进入"
                + "（原本系统没开解锁直入的用户）。");
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        note.setAlpha(0.65f);
        note.setLineSpacing(dp(3), 1f);
        note.setPadding(dp(4), dp(6), 0, 0);
        column.addView(note);
    }

    private LinearLayout buildButtonBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        int pad = dp(20);
        bar.setPadding(pad, dp(8), pad, pad);

        Button refresh = new Button(this);
        refresh.setText("刷新");
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                render();
            }
        });
        bar.addView(refresh, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button copy = new Button(this);
        copy.setText("复制诊断报告");
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copy();
            }
        });
        bar.addView(copy, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return bar;
    }

    private String report() {
        StringBuilder sb = new StringBuilder();
        String wallet = Conf.walletPackage();
        String gateway = Conf.gatewayPackage();

        sb.append("包名 ").append(getPackageName()).append('\n');
        sb.append("版本 ").append(BuildInfo.VERSION_NAME)
                .append("（").append(BuildInfo.VERSION_CODE).append("）\n");
        sb.append("作者 ").append(BuildInfo.AUTHOR).append('\n');
        sb.append("解锁后直接进入 ").append(Prefs.unlockDirect(this) ? "开" : "关").append('\n');

        sb.append("\n目标应用  ").append(wallet).append('\n');
        String walletVer = ActivityProbe.appVersion(this, wallet);
        sb.append("          ").append(walletVer == null ? "未安装" : "v" + walletVer).append('\n');

        sb.append("Google Wallet  ").append(gateway).append('\n');
        String gwVer = ActivityProbe.appVersion(this, gateway);
        sb.append("          ").append(gwVer == null ? "未安装" : "v" + gwVer).append('\n');

        sb.append("NFC 默认支付组件\n          ").append(safeNfc()).append('\n');
        sb.append("解锁方式  ").append(UnlockHelper.describe(this)).append('\n');

        String conf = Conf.sourcePath();
        sb.append("配置文件  ").append(conf.isEmpty() ? "未找到（内置默认值）" : conf).append('\n');
        sb.append("日志      ").append(Conf.LOG_PATHS[0]).append('\n');
        sb.append("LSPosed 日志过滤：logcat -s ").append(DevLog.TAG).append('\n');

        sb.append("\n钱包里的刷卡页白名单\n");
        List<ActivityProbe.Entry> list = ActivityProbe.list(this);
        int shown = 0;
        for (ActivityProbe.Entry e : list) {
            if (!e.autoInject()) {
                continue;
            }
            if (shown++ >= 8) {
                break;
            }
            sb.append("  ✓ ").append(e.name).append('\n');
        }
        if (shown == 0) {
            sb.append("  （读不到，应用可能未安装）\n");
        }
        return sb.toString();
    }

    private String safeNfc() {
        try {
            String v = NfcControl.current(this);
            if (v != null && !v.isEmpty()) {
                return v;
            }
            // 读不到时把 root 的真实状态摊开，免得只看到一句「读不到」
            Shell.Result r = Shell.su("id -u");
            if (r.ok && "0".equals(r.output.trim())) {
                return "读不到（su 可用，但 settings get 失败）";
            }
            return "读不到（" + r.output + "）";
        } catch (Throwable t) {
            return "读取失败：" + t.getClass().getSimpleName();
        }
    }

    private void copy() {
        try {
            Object svc = getSystemService(Context.CLIPBOARD_SERVICE);
            if (svc instanceof ClipboardManager) {
                ((ClipboardManager) svc).setPrimaryClip(
                        ClipData.newPlainText("honor-wallet-gpay", report()));
            }
            WalletLauncher.toast(this, "已复制诊断报告");
        } catch (Throwable t) {
            DevLog.e("copy failed", t);
            WalletLauncher.toast(this, "复制失败：" + t.getClass().getSimpleName());
        }
    }

    private void addTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        tv.setGravity(Gravity.START);
        tv.setPadding(0, 0, 0, dp(12));
        column.addView(tv);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
