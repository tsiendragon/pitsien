# Android 会话时间线气泡布局修正 — 部分完成

## 改动文件
- `apps/dashboard/android/app/src/main/java/com/sam/pidash/ui/live/NativeTranscriptCards.kt`
- `apps/dashboard/android/app/src/test/java/com/sam/pidash/ConversationTimelineTest.kt`

## 已修复（有测量证据）

### 1. 单行用户气泡高度只由正文决定（截图问题 2，已修）
原因：`primaryContainer` 背景和 32 dp 纵向 padding 画在**整行**上，而这一行的高度由 48 dp 的
`IconButton` 撑起 → 单行消息底部多出一条空白。

现在：行高仍为 48 dp（触控目标不变），但背景/圆角/padding 挪到正文 `Column` 上，气泡按文字
高度居中于行内，多出的高度变成行间距。

Robolectric 实测（w360dp-h800dp-xhdpi，单行 "run it again"）：
- 修复前：气泡 100×**72** px，内边距上下各 2 dp，文字上下余 7 dp → 底部空白约 24 dp
- 修复后：气泡 44×**63** px，文字垂直居中，气泡仅 = 20 sp 行高 + 7 dp×2

菜单触控目标仍为 96×96 px = 48×48 dp。

### 2. 三点菜单与正文宽度（截图问题 1，部分）
已实现并验证：⋮ 只占自己 48 dp 的一列，正文右边界正好贴到该列左边界（不再二次缩进），
并且气泡在有菜单时尾部 padding 由 0 收紧为 4 dp。

**但“不再永久占用宽度”未能做到**：把 48 dp 目标放进 32 dp 列、靠 `wrapContentSize(unbounded)`
溢出到行边距的写法，Compose 会把指针输入裁剪到子节点自身边界，溢出部分**点不到**。
已由临时探针 `OverflowTargetProbeTest`（已删除）实测：溢出 2 dp 的四个方向点击 `opens=0`，
只有目标矩形内部中心 `opens=1`。因此该方案会让无障碍触控目标实际失效，已回退，
`MessageMenuTarget = 48 dp` 一列是当前能同时满足“48 dp 可点”与“不遮挡正文”的唯一简单实现。

## 测试
新增 2 例（`ConversationTimelineTest`）：
- `aShortUserBubbleIsAsTallAsItsTextNotAsTallAsTheMenuTarget` — 单行气泡高度 < 40 dp（修复前为 72 px
  ≈ 24 dp 空白）、菜单仍 ≥ 48 dp、正文在气泡内垂直居中。
- `theReplyMenuTakesOnlyItsOwnTouchTargetOutOfTheReadingColumn` — ⋮ 宽正好 48 dp、正文左边界不二次
  缩进、正文右边界 ≤ ⋮ 左边界、⋮ 右边界贴到列表右内边距。此例是护栏，**改动前也通过**，
  不构成宽度问题的回归证据。

命令与结果：
```
export JAVA_HOME=/home/tsien/devtools/jdk-17 ANDROID_HOME=/home/tsien/Android/Sdk
cd apps/dashboard/android
./gradlew --offline :app:testDebugUnitTest \
  --tests "com.sam.pidash.ConversationTimelineTest" \
  --tests "com.sam.pidash.TextCopyTest" \
  --tests "com.sam.pidash.LiveCompleteTranscriptTest" \
  --tests "com.sam.pidash.DesignTokenGuardTest"
```
→ BUILD SUCCESSFUL（四个 suite 全绿；本机需手动设 JAVA_HOME/ANDROID_HOME，
否则报 `JAVA_HOME is not set` / `SDK location not found`）。

## 未验证
- 宽度问题未真正减轻；若必须再抢回宽度，唯一不牺牲 48 dp 的路径是把 ⋮ 移到气泡外的独立
  行/浮动位置（更大改动，需重做气泡右对齐策略）。
- 未跑全量 `:app:testDebugUnitTest`、未跑 `assembleDebug`、未在真机/TalkBack 验证。
- 未跑 roborazzi 截图基线（`conversation-timeline*.png` 断言为相对检查，未重新录制）。

## 下一步（单条）
若要继续宽度问题：只在 `compactAssistant` 上把 ⋮ 改为正文首行右侧的 48 dp 占位 +
正文 `padding(end = 48.dp)` 之外再让后续行回流（需要自定义 layout，`SubcomposeLayout`
或 `Layout` 手写多行绕排），并保留现有 2 个测试作为回归护栏。