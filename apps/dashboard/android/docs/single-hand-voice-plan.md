# Android 单手语音输入 · 方案与施工计划

范围：**只做 Android app**（`apps/dashboard/android`）。Web/PWA 不改。

## 1. 问题（现状证据）

- `ui/live/ComposerPill.kt:123-144`：mic 是胶囊**内部** 44dp `IconButton`，右侧紧邻「中止」和「发送」。
  拇指落在右下角时，一排 3-4 个可点元素叠在一起，误触是布局必然。
- mic 是**点击切换**（`toggle()`）：点错一次就进录音，必须再点一次才停；`data/voice/VoiceInputController.kt:100`。
- `ui/live/LiveSessionScreen.kt:966` bottomBar 自带 `imePadding()`，录音入口跟键盘一起上下跑。
- 录音态视觉很弱：只有 34dp 圆底 + 9dp 小方块（`ComposerPill.kt:135-139`），单手时眼睛常常没在看屏幕。

## 2. 业界参照（已定型，不开放讨论）

| 参照 | 采用的部分 |
| --- | --- |
| WhatsApp / Telegram / Signal | 按住说话 → **上滑锁存**免提、**左滑取消**；这是用户已有肌肉记忆 |
| Material 3 FAB | 56dp 直径、距安全边 16dp、不与 bottom nav 重叠、不遮挡内容主操作 |
| ChatGPT 语音模式 | 录音态的视觉强度：整块显式状态，而不是小图标变色 |
| iOS 听写 / Gboard | 触觉节奏：开始一次、结束一次；误触给"没录上"的短反馈 |

最终形态：**M3 FAB 的尺寸与位置 + WhatsApp 的按住/上滑/滑动取消手势 + ChatGPT 的录音态视觉**。

## 3. 设计决定

1. **设置项** `单手语音`：`关 / 左手 / 右手`，默认 `关`。写入 `data/local/SettingsPrefs.kt`（照 `collapseKeyboard` 写法），UI 在 `ui/backends/BackendsScreen.kt` 的「输入」分组。
2. **关闭时行为完全不变**：`ComposerPill` 内的 mic 保留，点击切换，现有测试不动。
3. **开启时**：`ComposerPill` 隐藏内部 mic（`onVoice = null`），改由悬浮在 composer 上方的 `VoiceHoldFab` 承担语音入口 —— 全屏只有一个语音入口。
4. **FAB 规格**：直径 56dp，外圈 8dp 触摸缓冲（命中 72dp），距所选侧边 16dp，垂直贴 composer 上沿 +12dp（用 `onGloballyPositioned` 量 composer 高度，不写死）。
5. **手势**：
   - 按下 <150ms 抬起 → 视为误触，不录音，短震动 + 提示"按住说话"。
   - 按下 → 开始录音；松手 → 结束并上屏（复用 `startVoice()` / `voice.stop()`）。
   - 按住后手指上移 >30dp → 锁存免提（松手不结束），再点一次结束；此态需常驻可见提示。
   - 按住后手指左移 >80dp → 取消本次录音（`voice.cancel()`），松手不写入文字。
   - 触觉：开始一次、结束一次；取消给一次不同节奏的反馈。
6. **录音态**（ChatGPT 参照）：FAB 变红 + 外圈脉冲；composer 上方出现一行实时识别文字与时长；免提锁存时该行常驻并显示"点击结束"。
7. **TalkBack**：FAB 保留 `onClick` 语义 = 开始/结束切换（走 `voice.toggle()`），按住手势只作为额外路径；`contentDescription` 随阶段变化。
8. **不做**：`SYSTEM_ALERT_WINDOW` / `TYPE_APPLICATION_OVERLAY` 系统级悬浮窗（需单独权限引导 + 前台服务），其它 App 内悬浮属另一件事，不在本轮。

## 4. 施工步骤

### 步骤 1 · 设置与纯逻辑（无 UI 风险）
- `SettingsPrefs`：`VoiceHand`（`off/left/right`）字段 + setter，照 `CodeFontScale.fromStorage` 的写法做 `fromStorage`。
- `BackendsScreen`：新增「单手语音」段（SegmentedTabs：关/左手/右手 + 一行说明）。
- 抽 `ui/live/VoiceHoldGesture.kt`：纯函数判定按住/上滑锁存/左滑取消/误触，输入为时间与偏移，输出为 sealed 动作。**无 Compose 依赖，可 JVM 单测**。
- 测试：`VoiceHoldGestureTest`（各类边界：149ms/150ms、30dp、80dp、先上滑后左滑）。

### 步骤 2 · FAB 组件
- 新文件 `ui/live/VoiceHoldFab.kt`：
  - 视觉：56dp 圆，idle 用 `surfaceVariant` + mic 字形；listening 用 `errorContainer` + 脉冲；connecting/transcribing 用 `CircularProgressIndicator`。
  - 手势：`pointerInput` 处理 down/move/up，交给步骤 1 的纯函数判定。
  - 语义：`onClick` + 动态 `contentDescription`，`testTag("voice-hold-fab")`。
  - 无障碍：`LocalHapticFeedback` 开始/结束各一次。
- 测试：`VoiceHoldFabTest`（Compose UI test：短按不触发、按住触发、上滑锁存后再点结束、左滑取消）。

### 步骤 3 · 接入 LiveSessionScreen
- `Scaffold` 内容改为 `Box`，transcript 区外包一层。
- FAB 定位：`Modifier.align(左/右对齐)`，`onGloballyPositioned` 量 bottomBar 高度，`padding(bottom = 高度 + 12dp)`；`imePadding()` 让它随键盘上移。
- 开启单手模式时把 `onVoice = null` 传给 `ComposerPill`。
- 录音态文字行：接在现有 `voiceState` 展示逻辑旁。
- **黄金截图要重跑**：`ScreenshotTest` / `PageStyleScreenshotTest` 若受 bottomBar 结构变化影响，按新渲染更新基线；若只是新增悬浮层，则必须证明关闭单手模式时截图零差异。

### 步骤 4 · 文档与验收
- 更新 `docs/single-hand-voice-result.md`：改了什么、怎么验、截图路径。
- `HANDOFF.md` 补一行当前状态。
- 验收命令（本机已实测通过）。先设置两个环境变量，没有它们 Gradle 会以 "SDK location not found"
  或找不到 java 失败：
  ```bash
  : "${ANDROID_SDK:=你的 Android SDK 目录}"
  : "${JDK17:=你的 JDK 17 目录}"
  cd apps/dashboard/android
  ANDROID_HOME="$ANDROID_SDK" ANDROID_SDK_ROOT="$ANDROID_SDK" \
  JAVA_HOME="$JDK17" ./gradlew testDebugUnitTest --offline
  ```
  注意：**用 `testDebugUnitTest` 而不是聚合任务 `test`**。
  `test` 会连带跑 `testReleaseUnitTest`，而 `SessionDetailMockScreenshotTest` 引用的 `ui/mock` 只在
  `app/src/debug/` 下，release 单测拿不到——这是既有结构问题（该测试与 `build.gradle.kts` 均无改动），
  与本轮改动无关，不要为了让它通过去动 `ui/mock` 的可见性。
- 真机验收清单（本机无设备，列为待办不代做）：
  - 左手/右手各按 10 次，误触率与单手可达性；
  - 按住说话 → 松手上屏；上滑锁存 → 连续说 → 点结束；
  - 左滑取消后草稿未变化；
  - 键盘弹起时 FAB 不被遮挡、不跳动；
  - TalkBack 下可双击开始/结束。

## 5. 并发与文件冲突

`LiveSessionScreen.kt` 在本轮开始前**已有未提交改动**（`cacheLoading` / 缓存横幅，属另一个会话）。
步骤 1 与步骤 2/3 会碰同一批文件，**必须串行**；子代理只碰本文件「4. 施工步骤」列出的路径，不整理、不提交其它改动。