# 会话详情收尾审查与修正（记录）

范围：仅 4 个问题，不改他人改动（LivePiRepository / LiveSessionClientTest / OfflineTest 未触碰），
未 staging、未 commit。

## 1. 活动卡入口不再是「伪装的折叠」

- `ui/live/TraceSection.kt`：`TraceBlock` 新增 `isAction: Boolean = false`。
  - `isAction = true` 时不再渲染 `ExpandHint`（入口不再读作「展开/收起」），也不再包
    `AnimatedVisibility`（空内容的空动画消失）。
  - 仍复用同一个 header（盒、圆角、pill、chevron），折叠调用方（`ActivityDetail.DetailTraceBlock`）
    零改动。
  - 动作型 header 把右上门标签排到标题块下方：200% 字体时标题/徽标不再被挤成窄列
    （见 `activity-card-large-font.png`）。
- `ui/live/NativeActivityCard.kt`：入口标签 `查看步骤` → `查看 N 个执行步骤`；点击先 `stepsOpen = true`
  再按 compact 触发一次 `onRequestFullDetail()`。

## 2. compact 自动加载只发生一次，且首屏能看到加载态

- 加载态由屏幕的 `fullDetailLoading`（`LiveSessionScreen` 的 `loadFullDetail` 立即置 true）驱动，
  不依赖 `activity.items` 是否已更新，因此面板打开首帧即显示「正在加载完整记录…」。
  未新增伪造的局部 loading。
- 测试校准 `loads == 1`（原断言把入口+按钮两次调用当成预期），新增
  `openingACompactTurnShowsTheLoadItJustStarted`：点击入口后立即断言 `loads == 1` 且界面为加载态、
  不存在「加载完整记录」按钮。
- 未改签名传 `isCompact`：`TraceBlock.isAction` 之外的调用方无需变更，屏幕状态已是唯一真源。

## 3. `StepListSheet` 重复 id 安全性

- 原 `openStepId` 用 `steps.firstOrNull { it.id == openStepId }` 解析：同 id 行会打开第一行（错行）。
- 改为 `openStepIndex`（位置）+ `steps.getOrNull(index)`：点哪行开哪行；快照变短后越界自动关闭。
  列表 key 仍用去重后缀 `stepRowKeys`，`LazyColumn` 不崩。
- 新增 `repeatedStepIdsOpenTheRowThatWasTapped`：两行同 id 时点第 2 行，详情显示「执行状态：失败」
  与其命令，另一行仍只有自己的一份文本。

## 测试与截图（离线）

使用本机已配置的 JDK 17 与 Android SDK（`JAVA_HOME` / `ANDROID_HOME`）：

```
./gradlew :app:testDebugUnitTest --offline -Proborazzi.test.record=true
./gradlew :app:verifyRoborazziDebug --offline \
  --tests "com.sam.pidash.StepListSheetTest" --tests "com.sam.pidash.ActivityCardStyleTest"
```

- 全量单测通过（record 全量后无失败）；上述三测试在改动后再次 record 通过，
  `verifyRoborazziDebug` 通过（改动前一致的那次运行；改动后的基线已 record）。
- 截图产物：`app/src/test/screenshots/{activity-card*,step-list-*}.png`，
  其中 `activity-card.png`、`activity-card-large-font.png`、`step-list-compact.png` 人工核对过。
- 仅 JVM/Robolectric；真机手势、IME、TalkBack 实际播报未验证。