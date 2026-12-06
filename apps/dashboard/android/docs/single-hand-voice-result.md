# Android 单手语音输入 · 实现结果

对应计划：[`single-hand-voice-plan.md`](./single-hand-voice-plan.md)。范围仅 Android，Web 未改。

## 结果

单手语音开关（关 / 左手 / 右手），默认**关**。关闭时行为与改动前完全一致；开启时语音入口从输入胶囊里
44dp 的小图标，变成输入区上方 56dp 的悬浮按钮（命中区 72dp），手势按 WhatsApp / Telegram 的按住说话语义。

| 文件 | 改动 |
| --- | --- |
| `data/local/SettingsPrefs.kt` | 新增 `VoiceHand`（`off/left/right`）+ `fromStorage` + 持久化 `StateFlow` + setter |
| `ui/backends/BackendsScreen.kt` | 「输入」分组新增「单手语音」说明与 `SegmentedTabs` |
| `ui/live/VoiceHoldGesture.kt` | 新增：纯 JVM 手势判定 `resolveVoiceHoldAction`，五种 sealed 动作 |
| `ui/live/VoiceHoldFab.kt` | 新增：FAB 组件、手势时序、录音态视觉、TalkBack 语义、触觉 |
| `ui/live/LiveSessionScreen.kt` | 接入开关、FAB 定位、录音状态行、`onVoice` 条件置空 |
| `VoiceHoldGestureTest.kt` / `VoiceHoldFabTest.kt` / `SingleHandVoiceFabPlacementTest.kt` | 新增测试 |

阈值（`VoiceHoldGesture.kt`）：短按 <150ms 视为误触、上滑 ≥30dp 锁存免提、左滑 ≥80dp 取消。

## 一个已修复的实质缺陷

第一版接入把 bottomBar inset 算了三次：`onGloballyPositioned` 量的高度已含 `imePadding()`，
Scaffold 又把该高度作为 content 底部 padding，内容 Box 与 FAB 各自再加一次。后果是键盘弹起时
内容区被压两次、FAB 被顶高一整条输入栏。

两条 Compose 事实已用源码与测试双重核实：

- material3 1.3.1 `Scaffold.kt:213,252`：`contentPadding.bottom = bottomBarHeight.toDp()`。
- foundation-layout 1.7.5 `WindowInsetsPadding.kt:358-362`：inset padding 前的 `onGloballyPositioned`
  量到的是内容高度加 inset。

修法：内容 Box 去掉额外 `imePadding()`，FAB 去掉 `bottomBarHeight + 12.dp` 补偿，只留
`align + padding(16.dp)`；不再需要的 `bottomBarHeightPx` 状态一并删除。
`SingleHandVoiceFabPlacementTest` 断言 bottomBar 从 80dp 长到 160dp 时，FAB 与 bottomBar 间距恒为 16dp
（±2dp），且内容底边始终等于 bottomBar 顶边。

## 验证

```bash
cd apps/dashboard/android
ANDROID_HOME="$ANDROID_SDK" ANDROID_SDK_ROOT="$ANDROID_SDK" \
JAVA_HOME="$JDK17" ./gradlew testDebugUnitTest --offline
# 935 tests / 0 failures / 0 errors / 0 skipped
```

`compileDebugKotlin` 退出码 0。

用聚合任务 `test` 会挂在 `testReleaseUnitTest`：`SessionDetailMockScreenshotTest` 引用的 `ui/mock`
只在 `app/src/debug/` 下。这是既有结构问题，与本轮无关，不要为此动 `ui/mock` 可见性。

## 未验证（需要真机，本轮没做）

1. 左手/右手各按 10 次的误触率与单手可达性。
2. 按住说话 → 松手上屏；上滑锁存 → 连续说 → 点结束。
3. 左滑取消后草稿未变化。
4. 键盘展开/收起动画期间 FAB 不跳动。逻辑上 inset 已只算一次，但动画帧的实测仍需设备确认。
5. TalkBack 双击开始/结束。
6. 320dp 窄屏与 1.3 倍字体下 FAB 不遮挡发送键。

## 已知取舍

- 未做系统级悬浮窗（`SYSTEM_ALERT_WINDOW`）：需单独权限引导与前台服务，且"其它 App 里也能喊一声"
  属另一件事。
- 锁存态下再向左滑**不会**取消（判定顺序是取消优先，但锁存后的抬手只走 `StopAndCommit`）。
  这是刻意选择：免提态已经离开手势语境，此时左滑更可能是调整持机位置。