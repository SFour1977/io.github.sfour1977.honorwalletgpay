# 实现流程图（1.2.2）

> 三个执行环境：**钱包进程**（LSPosed 注入）、**system_server**（LSPosed 注入）、**模块进程**（root 通道）。
> GitHub 会渲染下面的 mermaid 图；纯文本版本见 README。

## 1. 模块加载

```mermaid
flowchart TD
    A[XposedInit.handleLoadPackage] --> B{pkg}
    B -->|android| C[KeyguardHooks.install]
    C --> C1["hook KeyguardController / ActivityTaskManagerService<br/>所有 dismissKeyguard(...IBinder...) 重载"]
    B -->|com.hihonor.wallet| D[WalletHooks.install]
    D --> D1["hook Activity.onCreate / onResume"]
    D --> D2["按白名单直接 hook<br/>SwipeCardActivity / QuickSwipeCardActivity"]
    D --> D3[打印候选 Activity 列表]
    B -->|其它| E[忽略]
```

## 2. 刷卡页出现 → 注入按钮

```mermaid
flowchart TD
    A[用户双击电源键] --> B[荣耀钱包 SwipeCardActivity 到前台]
    B --> C[Activity.onResume 被 hook]
    C --> D{类名在白名单里?}
    D -->|否| Z[return，不注入]
    D -->|是| E["后台线程 NfcControl.restoreHonor()<br/>当前默认支付是 Google 就切回荣耀"]
    E --> F["injectButton()：decorView 右下角加 G Pay 药丸<br/>淡入 + 水波纹 + 按压反馈"]
```

## 3. 点按钮（开关「解锁后直接进入」= 开）

```mermaid
flowchart TD
    A[点 G Pay] --> B["RootBridge.getUnlockDirect()<br/>ContentResolver.call → 模块进程读 SharedPreferences"]
    B --> C{锁屏中 且 开关开?}
    C -->|否| L[直接 switchAndLaunch]
    C -->|是| D["KeyguardManager.requestDismissKeyguard(activity)"]
    D --> E{验证结果}
    E -->|onDismissSucceeded| F[等 300ms 让 bouncer 收起]
    E -->|onDismissCancelled / Error| Z[结束，不跳转]
    F --> L
    L --> M["后台线程：NfcControl.switchToGoogle()"]
    M --> N{直写 Settings 成功?}
    N -->|是| O[刷新 NFC 路由]
    N -->|否| P["RootBridge.setNfc → 模块进程<br/>su -c settings put secure nfc_payment_default_component"]
    O --> Q["WalletLauncher.launchSync()"]
    P --> Q
    Q --> R{root am start 成功?}
    R -->|是| S["am start -f 0x18800000 -a …QUICKDRAW<br/>-n …/PresentationModeActivity"]
    R -->|否| T[直连 startActivity 兜底]
    S --> U[结束]
    T --> U
```

## 4. system_server：跳过锁屏（开关关 / 未解锁场景生效）

```mermaid
sequenceDiagram
    participant W as 钱包进程
    participant AMS as ActivityTaskManagerService
    participant KC as KeyguardController
    participant H as KeyguardHooks

    W->>AMS: am start (Google Wallet QUICKDRAW)
    AMS->>KC: dismissKeyguard(token, callback, msg)
    KC->>H: beforeHookedMethod
    H->>H: token → ActivityRecord.forTokenLocked()
    H->>H: 包名 == walletnfcrel && (类 == PresentationModeActivity || action == QUICKDRAW)
    alt 匹配
        H-->>KC: callback.onDismissSucceeded() + 吞掉原方法
        KC-->>AMS: 已「解锁」，不弹密码
    else 不匹配
        H-->>KC: 放行，正常弹密码/指纹
    end
```

## 5. 关键约束（为什么是这么设计的）

| 约束 | 后果 |
|---|---|
| 系统解锁界面只能由 keyguard 提供 | App 无法自己「解锁设备」，只能请求 |
| 传感器只在 keyguard 界面显示时启用 | 页面被 Wallet 覆盖时按指纹无反应（beta3 已证伪） |
| bouncer 跟随「发起请求的 Activity」 | 只能挂在钱包这一页，挂不到 Google Wallet 页上（beta4 已证伪） |
| 钱包进程没有 `WRITE_SECURE_SETTINGS` | 读写 NFC 组件必须走模块 uid + root |
| root 只授给模块 App | 不给荣耀钱包开 root |
