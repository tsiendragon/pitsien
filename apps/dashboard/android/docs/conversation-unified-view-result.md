# 单一连续对话（移除活动/完整双视图）— 进度与后续

## 已完成（磁盘上、可编译）

- `ui/live/ConversationStatus.kt`（新增）：纯投影 + 末尾行。
  - `backgroundTaskPhase()`（running/starting→RUNNING，succeeded/failed/cancelled/timed_out，未知保留 OTHER）
  - `backgroundSummary()`：真实计数（运行中/失败/超时/完成/取消/待确认）、`headline`、`detail`（title、exit、error）、`actionLabel`；
    snapshot 为 null 或 tasks 为空 → 返回 null（**不显示「未知」**）。
  - `conversationStatusLine(operationText, runningStepRows)`：有 running 工具摘要时返回 null（去重）。
  - `ConversationTail` 数据类：`statusLine` / `background` / `backgroundStale` / `subagent` / `proofJobs`，`rowCount`、`isEmpty`。
  - `ConversationStatusLine`（脉冲点+文案）、`ConversationBackgroundCard`（运行中/完成/失败/超时三态、stale 明示「上次同步 · 只读」、
    ≥48dp、chevrue 图标、点击进 `BackgroundCommandsDialog`）、`ConversationWorkRow`（子代理/证明任务入口）。
  - Tag：`ConversationStatusLineTag`、`ConversationBackgroundTag`、`ConversationSubagentTag`、`ConversationProofJobsTag`。

- `ui/live/ConversationTimeline.kt`：在他人新增的 `work`/`workStale` 参数**之后**追加可选参数
  `tail: ConversationTail`、`onOpenBackground`、`onOpenSubagent`、`onOpenProofJobs`；
  列表末尾追加单个 `item(key = ConversationTailKey = "conv-tail")`，内含状态行/后台卡/子代理/证明任务。
  其余（`WorkSummaryRow` 置顶、步骤下钻、keys）未动。

- `ui/live/LiveSessionScreen.kt`：
  - 删除 `viewMode`、`SegmentedTabs`（活动/完整）、菜单里的「视图：…」切换项、`LiveWorkStatusBar` 常驻状态条。
  - 删除旧「本轮活动卡」`LazyColumn`（`NativeActivityCard`）与「完整记录」`LazyColumn`（`DetailTraceBlock`/`NativeTimelineRow`）
    以及随之无用的 `openActivityId`+`ActivityDetailDialog` 接线、`traceExpansion`；移除不再使用的 import
    （`SegmentedTabs`、`LazyColumn`、`lazy.items`、`ActivityDetailRow`）。
  - 正文单一 `ConversationTimeline(rows = conversationRows, tail = conversationTail, …)`；空态条件改为
    `conversationRows.isEmpty() && conversationTail.isEmpty`。
  - `conversationTail = ConversationTail(statusLine = conversationStatusLine(operationText, runningStepRows),
    background = backgroundSummary(background), backgroundStale = …, proofJobs = workState.proofJobsLabel, subagent = null)`
    （子代理行由 `ConversationTimeline(work/...)` 负责，避免重复）。
  - `visibleCount = conversationRows.size + if (tail.isEmpty) 0 else 1`；`visibleTail` = tail 或最后一条会话行。
    `listState`/`scrollPolicy`/`automaticScroll` 去除 `viewMode` key；`BottomRefreshBox(gestureKey = sessionKey)`。
  - 保留：返回/标题副行/窄屏「重载·重启」/菜单（含后台命令、子 Agent、目标、证明任务入口）/审批卡/附件/ComposerPill/断连提示/缓存提示/compact 加载条。

- `docs/conversation-unified-view-plan.md`（新增）：本轮计划与验收项。

## 验证

```
export JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME
./gradlew --offline :app:compileDebugKotlin   # BUILD SUCCESSFUL（仅 FilePreviewDialog 的既有 deprecated 警告）
```

## 未完成（下一步）

1. **新增测试**（尚未写）：建议 `app/src/test/java/com/sam/pidash/ConversationTailTest.kt`
   - 纯投影：`backgroundSummary(null/空 tasks) == null`；running 计数；failed/timed_out/cancelled/succeeded 文案；focus 选失败优先；
     `conversationStatusLine("正在执行命令：…", 1) == null`、`(…, 0) != null`、`(null, 0) == null`。
   - 组件：`ConversationTimeline(rows=…, tail=ConversationTail(...))` 断言状态行/后台卡存在、无后台记录时
     `ConversationBackgroundTag` 不存在、stale 显示「上次同步 · 只读」、点卡片触发 `onOpenBackground`、
     有 running 工具摘要时不显示状态行（去重）、`ConversationTailKey` 只一行。
   - `ConversationTimelineTest` 现有 16 项应仍通过（新增参数都有默认值）。
2. 运行 `:app:testDebugUnitTest`（至少 `ConversationTimelineTest`、`SessionChromeTest`、`DesignTokenGuardTest`、
   `LiveWorkStatusBarTest`）与 `:app:assembleDebug`，确认无回归。
3. 注意：`LiveWorkStatusBar.kt` 与 `LiveWorkStatusBarTest.kt`/`ScreenshotTest` 仍在仓库中但已无调用方（另一任务可能仍在用，
   或应在本功能合并后删除）；两者当前可编译，暂未删除，以免与同文件任务冲突。
4. 与另一任务的新增改动：`LiveSessionScreen.kt` 中还保留其 `visibleWork`/`workStale` 与菜单子 Agent 入口；
   `ConversationTimeline.kt` 的 `work`/`workStale`/`WorkSummarySheet.kt` 全部保留兼容。