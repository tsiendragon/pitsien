# 5.94/build125 · 状态可见性 · 收尾结果（未提交、测试未跑通）

worktree `<worktree>`，HEAD `01c24e40`。

结论：**编译阻塞已解除；测试只改到 ConversationTailTest，尚未编译/运行；assembleDebug 与截图未做。**

## 1. 编译阻塞（已解决）

交接文档说 `data/repo/LiveHistory.kt` 缺 `import kotlinx.serialization.json.JsonElement` ——
并行任务已经补上（该文件第 5 行存在），**无需我再改**。

真正的阻塞是另一处，已修（一行，属明确编译修复）：

- `data/repo/LivePiRepository.kt:784` `loadOlderPage()` 末尾 `Result.success(Unit)` 缺 `return`
  → `e: ...:785:5 Missing return statement.`。改为 `return Result.success(Unit)`。

验证：
```
cd <worktree>/apps/dashboard/android
JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME \
  ./gradlew :app:compileDebugKotlin --offline     # BUILD SUCCESSFUL（仅既有弃用告警）
```

## 2. 源码小修（不改设计）

`ui/live/WorkSummarySheet.kt` `WorkSummaryRow`：stale 快照下 `running > 0` 时不再渲染
`PulsingDot(WorkSummaryRunningTag)`，改为 `StatusDot(onSurfaceVariant, 6.dp)`。
理由：呼吸灯是唯一「现在正在发生」的动效，而 LiveWorkStatusBar 已保证 stale 不显示运行副标题；
保留快照内容 + 「上次同步 · 只读」文案，但不用动效冒充实时。文案与 `primaryLine` 未改。

## 3. 测试改动（仅 ConversationTailTest 已改）

文件：`app/src/test/java/com/sam/pidash/ConversationTailTest.kt`

- 删除 `import WorkSummaryKey` / `assertNotEquals(WorkSummaryKey, ConversationTailKey)`。
- `itemCountMatchesTheListShapeForEveryCombination` 期望按 `rows.size + (0|1)` 重算：
  3 / 3 / 3 / 2 / 2 / 1 / 0（原 4/3/3/2/2/1/0）。
- Harness 增加 `workStale` 状态并透传给 `ConversationTimeline`，`push()` 支持 `workStale`。
- 重写 `subagentWorkIsOneDoorAndTheTailDoesNotRepeatIt` → `subagentWorkIsOneDoorInsideTheTailAndSitsAtTheEnd`
  （itemCount 期望 3，work 行只在末尾 tail item 内）。
- 新增测试：
  - `runningWorkNamesItselfAndBreathes`（「运行中」文字 + `WorkSummaryRunningTag`）
  - `aRunningWorkflowPrintsItsOwnStageAndTaskProgress`（`阶段 1/3 · 任务 1/4 完成`）
  - `aReallyFailedWorkflowShowsTheCrossNotADot`（`FailureGlyphTag` 计数 1 + 「待处理」）
  - `aStaleSnapshotStaysVisibleButNeverReadsAsLive`（标题保留 + 「上次同步 · 只读」+ 无呼吸灯 tag）
  - `tappingTheWorkLineOpensOneSheetAndStreamingKeepsItOpen`（点击开 `WorkSummarySheetTag`；推送新快照后仍开且列出新 agent）
  - `anEmptyWorkSnapshotDrawsNeitherWorkLineNorTail`
- 新增 fixture：`progressiveWorkflow()`、`failedWorkflow()`。

## 4. 未完成（下一次从这里继续）

1. `./gradlew :app:compileDebugUnitTestKotlin --offline` 未跑（上述测试改动**尚未编译**）。
2. 以下测试**未改**（交接文档的要求仍未落地）：
   - `ConversationTimelineTest`：工具摘要行 `FailureGlyphTag` / `SuccessGlyphTag` 断言（`useUnmergedTree = true`）。
   - `StepListSheetTest`：`StepListRow` 与 `StepDetailDialog` 的红叉/对勾断言。
   - `WorkSummarySheetTest`：`primaryLine` / `focusFailed` 单元、`WorkSummaryRunningTag` 呼吸灯、
     大字体 + 暗色截图（`work-summary-row.png` / `-large-font.png` / `-dark.png`）。
   - `LiveWorkStatusBarTest.cachedOrReconnectingSessionsDoNotShowStaleWorkbenchStatus`：仍只有
     `isWorking`/`label` 断言，建议补 `isStale == true`、`isExecuting == false`、`subagentWorkflow` 保留。
3. `:app:testDebugUnitTest`（指定 5 个测试类）未跑。
4. `:app:assembleDebug --offline` 未跑。
5. Roborazzi 截图未重新生成（record 后 verify 未做）。
6. 结果文档即本文件；未 commit、未 publish。

## 5. 可复现命令

```bash
cd <worktree>/apps/dashboard/android
export JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME
./gradlew :app:compileDebugKotlin --offline          # 已通过
./gradlew :app:compileDebugUnitTestKotlin --offline  # 下一步：先过这一步
./gradlew :app:testDebugUnitTest --offline \
  --tests 'com.sam.pidash.ConversationTailTest' \
  --tests 'com.sam.pidash.ConversationTimelineTest' \
  --tests 'com.sam.pidash.ui.live.WorkSummarySheetTest' \
  --tests 'com.sam.pidash.StepListSheetTest' \
  --tests 'com.sam.pidash.ui.live.LiveWorkStatusBar*'
./gradlew :app:recordRoborazziDebug --offline         # 截图 record
./gradlew :app:verifyRoborazziDebug --offline         # 截图 verify
./gradlew :app:assembleDebug --offline
```

## 6. 其他并行任务

- `data/repo/LiveHistory.kt`（历史分页任务）`JsonElement` import 已被其补齐，未由我改动。
- `LivePiRepository.kt` 的 `return` 缺失属该任务的新错误，我按「明确编译修复」补了一行，未回滚其逻辑。
- 未触碰 goal / voice / offline / 协议相关代码。