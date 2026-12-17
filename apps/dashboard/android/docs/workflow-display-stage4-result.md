# Workflow 展示改版 Stage 4 修复结果

日期：2026-12-17。基于 Stage 1–3 未提交工作树，修复 `workflow-display-review.md` 的 3 个缺陷；未提交 git，未改版本号或依赖。

## 缺陷修复

### 1. 完成态收成结果摘要

- `WorkflowCard.kt`：`liveWorkStatusLabel(workflow.status) == "已完成"` 且 workflow/completion 均未失败时，只显示中性 `SuccessGlyph` 头部、真实 completion 正文（最多 2 行）和 `workflow.progressLabel` 元信息；不再绘制阶段进度条、阶段行或呼吸点。无正文时不显示 `WorkOutputMissing`。
- stale 下相同终态也收成摘要，另保留“上次同步 · 只读”。失败态保留阶段和真实错误；失败卡片中的所有 running 阶段不再呼吸。被吸收 completion 自身失败时也按失败卡片展示。
- `LiveFeatures.kt`：把 `skipped` 纳入 `liveWorkStatusLabel` 的“已完成”映射，与既有完成状态集合一致。
- `WorkflowCardTest.kt`：完成态/light+dark/stale/200% 字体断言覆盖结果与真实 meta、无阶段行/进度条/呼吸点；失败态增加无呼吸断言。

### 2. 重复 workflowId 不再错挂

- `ConversationTimeline.kt` 的 `absorbConversationCompletions` 删除 workflowId/workId 对 workflow.id 的宽泛 `indexOfFirst` 回退。
- 现在仅非空 `completion.workId == row.launch.workId` 时吸收到 workflow，或 `completion.workId == row.agent.id` 时吸收到 Agent。未知/空 workId、只有 workflowId 时保持独立 Completion 行及真实 transcript 位置；同 workId 最新记录和 label 只读查找规则不变。
- `WorkflowCardTest.repeatedWorkflowLaunchesNeverGuessAnAnchorFromWorkflowId` 覆盖同一 workflowId 两次启动：未知 workId 不吸收且 label/位置正确；精确等于第二次 launch.workId 时只吸收第二行。

### 3. 较早 completion 点击后保留在 sheet

- `WorkCompletionCard` / `ConversationTimeline` 的 `onOpenCompletion` 改为传整个 `LiveWorkCompletion`。
- `LiveSessionScreen` 用 `selectedCompletion` 保存被点记录；completion、Agent、状态条和菜单入口分别设置/清空该状态，关闭 sheet 时也清空，避免入口互相污染。
- `WorkSummarySheet.kt` 新增纯函数 `focusedWork(work, subagentSelected, selectedCompletion)`：completion 点击时把被点对象补入聚焦列表并保留其正文；其它入口沿用原 agents/workflows/completions 筛选。
- `WorkSummarySheetTest` 构造 6 条记录、当前快照仅 `takeLast(5)`，点击最早一条后验证 `focused.completions` 含该对象，Compose sheet 可滚动显示其真实正文；另验证 Agent 聚焦不退化。

## 非阻塞清理

删除旧尾部摘要遗留的 `LiveWorkSummary.primaryLine`、`latestResult`、`focusFailed` 和 `WORK_RESULT_EXCERPT` 及对应死投影断言；保留仍被状态条/sheet 使用的 `focus`、`parts`、`headline`、`runningItems`、`pendingItems` 等。全 `app/src` 搜索确认已删符号零残留。

## 截图

只录制了：

- `app/src/test/screenshots/conversation-workflow-completed.png`
- `app/src/test/screenshots/conversation-workflow-completed-dark.png`

人工查看：light 为头部 + 结果正文 + 阶段/任务 meta；dark 无正文 fixture 为头部 + meta。两者均无阶段条、阶段行或呼吸点，符合 mock 的完成态信息层级。6 张 workflow running/completed/failed light+dark 在 targeted verify 中全部 unchanged。

未修改 `NativeTranscriptCards.kt`、`ConversationTimelineTest.kt`、任何既有 `conversation-*.png`，也未重录 `conversation-completion-card{,-dark}.png`。

## 验证

环境：

```bash
export JAVA_HOME=/home/tsien/devtools/jdk-17 ANDROID_HOME=/home/tsien/Android/Sdk
```

1. 编译：

```bash
./gradlew :app:compileDebugKotlin --offline
```

BUILD SUCCESSFUL。仅有项目既有 deprecation warnings。

2. 指定测试：

```bash
./gradlew :app:testDebugUnitTest --offline \
  --tests 'com.sam.pidash.ui.live.WorkflowCardTest' \
  --tests 'com.sam.pidash.ui.live.WorkStatusStripTest' \
  --tests 'com.sam.pidash.ConversationTailTest' \
  --tests 'com.sam.pidash.DesignTokenGuardTest' \
  --tests 'com.sam.pidash.ui.live.WorkSummarySheetTest'
```

BUILD SUCCESSFUL；70 tests / 0 failures / 0 errors / 0 skipped（19 + 13 + 23 + 6 + 9）。

3. 并行范围测试（只运行，未修改）：

```bash
./gradlew :app:testDebugUnitTest --offline --tests 'com.sam.pidash.ConversationTimelineTest'
```

BUILD SUCCESSFUL；48 tests / 0 failures / 0 errors / 0 skipped。合计两次串行测试 118 tests，全部通过。

4. 只录制两个 completed 用例：

```bash
./gradlew :app:testDebugUnitTest --offline \
  --tests 'com.sam.pidash.ui.live.WorkflowCardTest.completionIsAbsorbedWithoutADuplicateOrInventedBody' \
  --tests 'com.sam.pidash.ui.live.WorkflowCardTest.completedWorkflowWithoutABodyInventsNoResult' \
  -Proborazzi.test.record=true
```

BUILD SUCCESSFUL，2 张目标 PNG 更新，其它 PNG 未录制。

5. targeted verify：

```bash
./gradlew :app:verifyRoborazziDebug --offline --tests 'com.sam.pidash.ui.live.WorkflowCardTest'
```

19 tests / 2 failures / 0 errors / 0 skipped。6 张 workflow PNG unchanged；失败仅为：

- `conversation-completion-card.png` changed，diff 1.5144098%；
- `conversation-completion-card-dark.png` changed，diff 1.5368924%。

Roborazzi JSON 在 `app/build/test-results/roborazzi/results/`，compare 图在 `app/build/outputs/roborazzi/conversation-completion-card{,-dark}_compare.png`。人工检查 compare：差异是普通 assistant 消息/菜单位置及行高变化；completion 的标题、正文、kind、状态一致。该并行影响与独立 review 一致，未重录这两张基线。

## 遗留

- 上述 2 张 completion 截图需待并行消息布局改动与基线汇合后，由对应会话统一处理；不是本次回调签名产生的像素变化。
- 未运行全量测试或全量 Roborazzi，避免与并行会话争用 test-results 和无关基线。
