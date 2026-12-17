# 车机媒体控制器（CarMediaController）

跟随车机上正在播放的播放器，在悬浮窗里显示 **专辑封面 / 歌名 / 歌手**，并提供 **上一首 / 播放暂停 / 下一首**。
纯本地运行，不联网、不申请网络权限，无网络的车机同样可用。

- 包名：`com.carmedia.overlay`
- 版本：1.2（versionCode 3）
- minSdk 29（Android 10） / targetSdk 34（Android 14）
- 已编译产物：`CarMediaController-1.2.apk`（release 签名，可直接侧载；后续版本覆盖安装即可）

## 下载与更新

- 仓库根目录的 `CarMediaController-1.2.apk` 可直接下载安装。
- 每次推送代码，GitHub Actions 会自动构建 release APK（Actions → build-apk → Artifacts）。
- 打 tag（如 `v1.2`）会自动创建 Release 并附上 APK，分享给别人时发 Releases 页链接即可。
- 所有版本使用同一签名（`keystore/carmedia.jks`，口令见 `app/build.gradle`），新版本能直接覆盖安装、设置与权限保留。
- 发新版流程：改 `app/build.gradle` 里的 `versionCode`/`versionName` → 提交 → 打 tag → 推 tag。

## 工程结构

```
app/src/main/java/com/carmedia/overlay/
├── MainActivity.java              # 主界面：权限检查/引导（悬浮窗、通知使用权）+ 状态预览
├── MediaNotificationListener.java # NotificationListenerService：解析 MediaStyle 通知做兜底
├── BootReceiver.java              # 开机广播：拉起 MainActivity，权限齐备时恢复悬浮面板
├── MediaOverlayService.java       # 前台服务：TYPE_APPLICATION_OVERLAY 悬浮面板 + 控制按钮
└── MediaBridge.java               # 媒体状态中枢：MediaSessionManager / MediaController / 兜底
app/src/main/res/layout/
├── activity_main.xml              # 深色权限引导界面
└── overlay_panel.xml              # 悬浮面板（圆角封面 + 两行文字 + 三个按钮）
```

## 一、在 Android Studio 里一键出包

1. Android Studio（Koala 2024.1 及以上，内置 JDK 17）→ **Open** → 选择本工程根目录 `car-media-controller`。
2. 首次同步会自动下载 AGP 8.5.2 / Gradle 8.7 依赖，等待 Sync 完成（需要能访问 `dl.google.com` 与 `maven.google.com`）。
3. 菜单 **Build → Build App Bundle(s) / APK(s) → Build APK(s)**（debug 变体已配置成同一套签名）。
4. 点击弹窗里的 **locate**，产物在：

```
app/build/outputs/apk/debug/app-debug.apk
```

命令行出正式包（推荐，需 JAVA_HOME 指向 JDK 17）：

```bash
./gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

若同步报 JDK 版本错误：**File → Settings → Build, Execution, Deployment → Build Tools → Gradle → Gradle JDK** 选 17。

## 二、装到车机上

方式 A（推荐，车机开启 USB 调试 / 车机带 ADB）：

```bash
adb connect <车机IP>:5555        # 无线调试时
adb install -r CarMediaController-1.2.apk
```

方式 B（U 盘）：

1. 把 `CarMediaController-debug.apk` 拷到 U 盘，插入车机；
2. 用车机自带「文件管理」打开 APK；
3. 弹窗提示「未知来源应用」时，允许当前文件管理器安装；
4. 安装完成，桌面出现「车机媒体控制」图标。

## 三、车机上必须手动开的权限

装好后打开 App，按界面提示逐项开启（App 内已提供跳转按钮）：

| 权限 | 路径（各车机略有差异） | 作用 | 不给会怎样 |
| --- | --- | --- | --- |
| **通知使用权** | 设置 → 应用 → 特殊权限（或「通知与状态栏 / 通知使用权」）→ 车机媒体控制 → 允许 | 读取播放器 MediaSession 与 MediaStyle 通知（歌名/歌手/封面），并授予控制能力 | 面板显示「需要开启通知使用权」，读不到歌曲信息 |
| **悬浮窗 / 显示在其他应用上层** | 设置 → 应用 → 特殊权限 → 显示在其他应用上层 → 车机媒体控制 → 允许 | 用 `TYPE_APPLICATION_OVERLAY` 把控制面板画在车机界面之上 | 面板无法显示，App 不会静默失败，会弹提示 |
| **自启动 / 后台白名单** | 设置 → 应用 → 自启动管理（部分车机叫「开机启动」「后台运行白名单」「省电策略」）→ 允许 | 开机广播能拉起主界面并恢复悬浮面板；后台不被清理 | 开机后不会自动出现面板，需要手动打开 App |
| Android 13+ 通知权限 | 首次启动弹窗 → 允许 | 显示前台服务的常驻通知（面板运行提示） | 不影响控制功能，只是通知栏看不到运行状态 |

> 说明：通知使用权与悬浮窗权限都必须由用户在系统设置里手动确认，第三方 App 无法自动获取。

## 四、使用方式

- 打开 App → 两项权限齐备后会自动出现悬浮面板（首次会引导授权）。
- 面板外观可在 App 的「悬浮面板外观」里调：整体大小 80%–140%、背景不透明度 30%–100%、
  固定位置开关（关掉后可手指拖动）、9 宫格锚点（左上/上中/右上…右下）+ 水平、垂直微调（±120dp），改动实时生效并记住。
- 面板没有关闭按钮：下拉通知栏点「隐藏面板」，或在 App 里点「停止」。
- 面板内容跟随车机当前播放器实时刷新：切歌、暂停/播放、播放器退出、切换播放器、断开重连。
- 开机后若权限已给过，`BootReceiver` 会拉起主界面并自动恢复面板。

## 五、实现要点

1. **取播放信息**：`MediaSessionManager.getActiveSessions(notificationListenerComponent)` 拿 `MediaController`，
   读 `MediaMetadata` 的 title / artist / album / albumArt，优先播放中的会话；封面只给 URI 时异步解码并缓存。
2. **兜底**：`MediaNotificationListener` 解析 `NotificationListenerService.getActiveNotifications()` 里的
   MediaStyle 通知（title / text / bigIcon），并利用通知 extras 中的 `MediaSession.Token` 直接建 `MediaController`，
   覆盖那些不把会话标记为 active 的播放器；连会话都没有时，按钮退化为 `AudioManager.dispatchMediaKeyEvent` 媒体按键。
3. **控制**：`MediaController.getTransportControls()` 的 `skipToPrevious / skipToNext / play / pause`。
4. **实时刷新**：`MediaController.Callback`（metadata/playbackState/sessionDestroyed）+ `OnActiveSessionsChangedListener`
   + 通知回调，另加 1.2s 轮询兜底（部分车机播放器不派发回调）。
5. **Android 14 适配**：前台服务声明 `foregroundServiceType="specialUse"` 与 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`，
   配合 `FOREGROUND_SERVICE_SPECIAL_USE` 权限，避免 14 上启动前台服务被杀。

## 六、排错

- 面板提示「未检测到正在播放的媒体」：确认播放器正在播放，且该播放器会在通知栏生成播放控件（部分车机定制播放器不生成 MediaStyle 通知）。
- 有歌名但按钮无反应：该播放器未开放 transport controls，此时会退回媒体按键方案，需保证车机音频焦点正常。
- 重启车机后没有面板：检查「自启动/后台白名单」，部分车机重启后会清空第三方 App 的悬浮窗权限。
