# Live 会话标题紧凑 Goal 状态入口（本轮结果）

worktree：`<worktree>`（未提交、未发布、未改版本）

## 已完成的改动（只碰 4 个文件 + 2 个新文件）

| 文件 | 改动 |
|---|---|
| `domain/model/GoalSummary.kt` | 新增 `GoalSummary.needsAttention`（`needsUser > 0 \|\| stale != null`）、`goalChipLabel(summary, withPending)`（「目标 · 进行中/已暂停/已完成/未标注」，从不含 objective）、`goalChipDescription(summary)`（TalkBack 一行，说明待处理原因）。未改任何原有字段/语义。 |
| 新 `ui/live/GoalStatusChip.kt` | `GoalStatusChip`（48dp 触控，静态 `StatusDot` + 状态词，attention 时文字用 error 色并追加「待处理」；`compact` 时只留「目标 · 状态」+ 14dp `Icons.Filled.Warning`）；`SessionSubtitleRow`（副行 = 可选目标入口 + project/model，目标先用位，长路径/模型先截断）。无动画。 |
| `ui/live/LiveSessionScreen.kt` | 仅标题副行：`Row(spacedBy(5.dp))` → `SessionSubtitleRow(goalState, project/model, compactGoalChip, onOpenGoal = { showGoal = true })`，新增 `compactGoalChip = maxWidth < 480.dp \|\| fontScale > 1.2f`。复用既有 `showGoal` 与 `LiveGoalDialog`（暂停/恢复/清理、`/goal` 入口全部不变）。标题区没有新状态条。 |
| `test/.../GoalSummaryTest.kt` | +4 用例：needsAttention 各态、label 各状态且不含 objective、TalkBack 描述。 |
| 新 `test/.../GoalStatusChipTest.kt` | 14 用例：无 goal 不占位、active/paused/complete、宽屏 needsUser/stale 显示「待处理」、窄屏只留状态但保留警示语义、点击打开同一个 `LiveGoalDialog`（清理二次确认、暂停/恢复回调）、48dp 触控、大字体与长标题截图。 |

## 验证状态

- `GoalSummaryTest`：**BUILD SUCCESSFUL**（14 tests，含新增 4 个）。
- `:app:compileDebugKotlin`（worktree 全量）：**被其他任务的在途文件阻塞**——
  `data/repo/LivePiRepository.kt` 反复停在 `Missing return statement`（该任务正在同一 worktree 编辑
  `LiveHistory.kt` / `LivePiRepository.kt` / `LiveModels.kt` / `ConversationTimeline.kt` 等，文件时间戳在变动）。
  用 `git archive HEAD` 的干净副本 `/tmp/goalcheck` 只放我的文件时，`compileDebugKotlin` 通过，
  说明本轮 Goal 代码本身可编译。
- Compose UI 测试（`GoalStatusChipTest`、以及 HEAD 上本来就有的 `LiveGoalDialogTest`）在本机当前环境**全部因
  Robolectric 原生库缺失失败**：`UnsatisfiedLinkError: RenderNodeNatives.nCreate` /
  `Unable to load Robolectric native runtime library`。这是环境问题：主 checkout
  `<repo>` 跑未改动的 `LiveGoalDialogTest` 同样 4/4 失败。未改任何测试基础设施。
- 截图：`goal-chip-light` / `goal-chip-pending` / `goal-chip-large-font` / `goal-chip-long-title`
  未生成（record 跑不起来，同上原因）。`src/test/screenshots` 未新增图片。
- `assembleDebug`：未运行（依赖同一编译）。

## 下一步（新 session 的第一件事）

等 `LivePiRepository.kt` 那侧不再改动（`Missing return statement` 消失）后，在
`<worktree>/apps/dashboard/android` 重跑：

```bash
export JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME
./gradlew --offline :app:testDebugUnitTest --tests 'com.sam.pidash.GoalStatusChipTest' \
  --tests 'com.sam.pidash.domain.model.GoalSummaryTest' --tests 'com.sam.pidash.LiveGoalDialogTest' \
  -Proborazzi.test.record=true      # 先 record 生成 4 张 goal-chip-*.png
./gradlew --offline :app:testDebugUnitTest   # 全量
```

若 Robolectric 原生库仍缺失，需先解决该环境问题（与本次改动无关），再确认
`GoalStatusChipTest` 的 4 张截图落盘。