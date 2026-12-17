# Workflow 展示改版独立复核

复核日期：2026-12-17。复核对象为 Stage 1–3 的未提交工作树；没有修改任何源码、测试、截图或计划文档。

## 总结论：**需修复**

主要方向、投影、尾部摘要删除、薄状态条、现有 token 与 TalkBack 交互基本落地。但发现 **3 个本功能缺陷**，其中完成态没有收成摘要、同 workflowId 多启动可错挂结果属于直接行为偏差；较早 completion 的点击目的地会丢失对应记录则是接线与 sheet 数据边界不一致。

另有 **2 个 targeted Roborazzi 失败属于并行会话的消息布局影响**，不是本功能卡片缺陷；**1 个旧尾部摘要派生代码清理项建议非阻塞处理**。

复核期间并行会话仍更新 `NativeTranscriptCards.kt`、`ConversationTimelineTest.kt`，故下文以实际命令输出及当时的 Roborazzi JSON 为准；未重录任何截图。

## 1. 目标落地

### 已实现

- completion 经 `LiveProtocol.kt:289-302` 进入 transcript，`ConversationRow.Completion` 使用 `item.id` 形成稳定 key（`ConversationTimeline.kt:133-139,367-368`），`WorkCompletionCard` 在普通 row 渲染点出现（`ConversationTimeline.kt:585-588`），不是追加到底部。
- workflow 仍由精确 toolCallId 关联原位行（`ConversationTimeline.kt:169-170,190-195`），并有阶段条、阶段行、真实失败错误、stale 只读（`WorkflowCard.kt:120-162,184-220`）。
- `WorkStatusStrip` 位于投递方式之后、`ComposerPill` 之前（`LiveSessionScreen.kt:1303-1322`），无工作/stale/仅完成时返回 null（`WorkStatusStrip.kt:56-59`）。
- 全 `app/src` 搜索 `WorkSummaryRow|workOutsideTimeline|workWithoutWorkflows|WorkSummaryRunningTag|workOutsideTimelineRows` **零命中**；`ConversationTimeline` 不再接收 work 快照，`ConversationTail` 注释和字段明确只保留主 Agent、后台与 proof jobs（`ConversationStatus.kt:145-163`）。列表计数也只剩 history + rows + 0/1 tail（`ConversationTimeline.kt:667-685`）。

### 未完全实现

- **完成态没有收成摘要**：`WorkflowCard.kt:120-131` 无条件画阶段条和阶段行，`WorkflowCard.kt:213` 还会依据 stage 的 running 状态画呼吸点。已完成 light/dark PNG 都显示“已完成”标题、蓝色当前段、呼吸态“构建与测试”及完整三阶段；mock 的完成态是结果 + 元信息。这违反计划 `PLAN-workflow-display.md:6-7`。
- **多次启动可能错挂**：见第 2 项。故“精确吸收、无锚点 completion 保持真实位置”在 workflowId 重试边界尚未满足。

## 2. 数据真实性

### 通过部分

- 投影 id 含 workId + sequence/entry index，重复同 workId 不同 entry 保持不同 id（`LiveProtocol.kt:293`）；嵌套/旧顶层解析、时间戳、正文优先级、无正文与 preview 截断均由 `LiveFeatures.kt:360-405`、`LiveProtocol.kt:294-301` 实现。`LiveProtocolTest.kt:149-230` 覆盖上述情况和非 completion custom_message 忽略。
- `workflowId` 在共享 `workCompletion` 中透传（`LiveFeatures.kt:396-404`），fallback 在 workflow 时回填（`LiveFeatures.kt:784-790`）。`ActivityDetailGrouping` 与 `WholeMessageText` 跳过 completion，防止旧详情/导出重复正文。
- 未锚定同 workId 通过 remove + put 只保留最新 entry，再按 entry 原位置插回（`ConversationTimeline.kt:267-279,285-293`）。label 只用 agent/workflow/workId/launch/workflowId 精确匹配，没有用标题、时间或位置猜测（`ConversationTimeline.kt:301-317`）。
- 状态条所有计数来自 `liveWorkSummary`；label/progress/failed 来自 `LiveWorkItem`（`WorkStatusStrip.kt:58-98`），`liveWorkSummary` 的明细又来自实际 agents/workflows（`WorkSummarySheet.kt:173-200`）。无明细但聚合计数存在时使用真实计数，不编造 label。

### 缺陷

1. **同 workflowId 的多个真实启动，completion 缺 workId 对应关系时可被旧启动吸收。** `ConversationTimeline.kt:254-263` 先按 workId 找不到，再 `rows.indexOfFirst` 按 workflowId 找第一条。若两行 launch 都属于 `wf-1`，而 completion 只有 `workflowId=wf-1`、新 workId 或空 workId 无法对应，它会挂到第一条历史启动，而非最近的 `wf-1` 启动或真实 completion 位置。结果位置和 workflowId 透传因此可能误导读者。现有 `everyLaunchOfOneWorkflowKeepsItsOwnPosition`（`ConversationTimelineTest.kt:315-329`）只测启动，不测 completion；新增测试也未覆盖此边界。
2. **早期 completion 点击后 sheet 中查无此记录。** transcript 投影保留所有 completion，但 `workCompletions` 和 fallback 都 `takeLast(LIVE_COMPLETION_LIMIT)`，limit 为 5（`LiveFeatures.kt:408,811,828-844`）。卡片点击只传 workId（`LiveSessionScreen.kt:1548-1551`），sheet 只能从被截断的 `current.completions` 过滤（`LiveSessionScreen.kt:1728-1746`），UI 也只渲染该列表（`WorkSummarySheet.kt:224-228,322-328`）。当目标不在最近 5 条且已无 work 行时，会打开“当前没有子 Agent 或工作流记录”的空 sheet（`WorkSummarySheet.kt:243-250`），看不到刚点击的真实结果。应把被点击的 completion 传入现有只读 sheet，或让其数据源保留可按 workId 查询的记录。

## 3. 测试诚实性

- `WorkSummarySheetTest.kt` 仅把 `LiveWorkCompletion` import 从 remote 改为 domain，sheet 行为约束保留。
- `ConversationTimelineTest.kt` 本功能相关改写主要删除已消失的 `workOutsideTimeline` 投影断言，新增/保留原位、点击详情、tail item 数约束；`ConversationTailTest.kt` 将 7 个已删除尾部工作行测试替换为五类 work 快照均无尾部摘要，并保留无锚点不回落到底部、列表计数及点击 Agent 的断言。未发现靠放宽新行为断言来掩盖本功能问题。
- 同文件 `ConversationTimelineTest.kt:1325` 起的回复正文/浮动菜单重写属于并行会话，不纳入本功能评价。
- `WorkflowCardTest` 17 个用例覆盖运行/完成/失败 light+dark、无正文、stale、超过四阶段、详情 sheet、真实位置、同 workId 最新记录、agent 和 workflow label、48dp；`WorkStatusStripTest` 13 个用例覆盖 null/stale/仅完成、单项/多项运行、失败/非失败待处理、无明细、TalkBack、48dp、glyph、200% 单行和三张截图。覆盖总体良好。
- 功能范围测试未见 `@Ignore`、被注释的 `@Test/assert` 或跳过开关。缺失的回归用例为：完成态不得有运行阶段/呼吸点、同 workflowId 多启动吸收、超过 5 条后点击旧 completion；现有截图反而固定了完成态的错误展示。

## 4. 设计规则

- `DesignTokenGuardTest` 通过；新文件人工搜索无 `Color(0x...)`、`MaterialTheme.typography.`、文本 `›` 或新增非 Tints 的相关 scheme alpha。
- workflow 使用 `Radii.card`、`Hairline`、`Tints.Hairline/Tint`、`PiType`、`Spacing`，箭头为 AutoMirrored 图标（`WorkflowCard.kt:72-84,108-112`）。completion 与 strip 同样只使用现有 token。
- `app/build.gradle.kts`、`gradle/libs.versions.toml` 等构建/依赖文件无工作树 diff；没有新增依赖或版本号改动。
- 新增可见文案与 TalkBack 均为中文；技术 ID、真实错误和类型名按原记录展示。

## 5. 可访问性 / 交互

- `WorkflowRowTag`、`WorkflowRowRunningTag` 保留；卡根节点合并 semantics，描述前缀为“查看工作流详情：label”，含 callId、状态、progress、输出和 stale 只读（`WorkflowCard.kt:47,62-83`）。48dp 和打开 `WorkflowDetailSheet` 的用例通过。
- `WorkCompletionCard` 有 `CompletionCardTag`、48dp、workId 回调及“查看工作结果：title”描述（`WorkCompletionCard.kt:35,67-90`）。但旧 completion 的 sheet 目的地存在第 2 项缺陷。
- `WorkStatusStrip` 的 tag、running tag、48dp、onClickLabel、合并 description 完整（`WorkStatusStrip.kt:36-37,56-103,121-153`）；点击清空单项选择并打开现有只读 `SubagentWorkflowDialog`（`LiveSessionScreen.kt:1312-1319,1750-1758`）。菜单入口仍保留。

## 6. 误改检查

- `git diff --stat` 显示 `NativeTranscriptCards.kt` 与 10 张既有 `conversation-*.png` 已修改，但这是用户明确指定的并行会话范围；本复核没有触碰它们，也不将其判为本功能缺陷。
- 时间证据：本功能 `WorkflowCard.kt` mtime 10:10:38、`WorkCompletionCard.kt` 10:01:07、`WorkStatusStrip.kt` 10:37:33；并行 `NativeTranscriptCards.kt` 在复核期间仍更新到 10:53:40，既有 `conversation-history-capped.png` 为 10:47:23，新 workflow running 基线为 10:23:33。与阶段结果记录“未修改并行文件”的声明一致。
- `docs/workflow-display-mock.html` 和 `.png` 都是未跟踪文件，无法用 git 历史证明“未改”；其 mtime 分别为 01:40:07、01:40:22，明显早于 Stage 1–3 源码及阶段结果（09:43–10:45），未发现被实现阶段改动的迹象。

## 7. 实际验证

工作目录 `/home/tsien/repos/pitsien/apps/dashboard/android`，环境：

```bash
export JAVA_HOME=/home/tsien/devtools/jdk-17 ANDROID_HOME=/home/tsien/Android/Sdk
```

### 编译

```bash
./gradlew :app:compileDebugKotlin --offline
```

**成功**，15 actionable tasks，全部 up-to-date。

### 指定单元测试

```bash
./gradlew :app:testDebugUnitTest --offline \
  --tests 'com.sam.pidash.ui.live.WorkflowCardTest' \
  --tests 'com.sam.pidash.ui.live.WorkStatusStripTest' \
  --tests 'com.sam.pidash.data.remote.LiveProtocolTest' \
  --tests 'com.sam.pidash.data.remote.LiveFeaturesCompletionTest' \
  --tests 'com.sam.pidash.domain.model.ActivityDetailGroupingTest' \
  --tests 'com.sam.pidash.domain.model.WholeMessageTextTest' \
  --tests 'com.sam.pidash.ConversationTailTest' \
  --tests 'com.sam.pidash.ConversationTimelineTest' \
  --tests 'com.sam.pidash.ConversationVisualStyleTest' \
  --tests 'com.sam.pidash.DesignTokenGuardTest' \
  --tests 'com.sam.pidash.ui.live.WorkSummarySheetTest'
```

**BUILD SUCCESSFUL，174 tests / 0 failures / 0 errors / 0 skipped**（各当前源码 @Test 数：17+13+27+14+5+9+23+48+5+6+7=174）。这里普通 test task 不执行 Roborazzi 的 verify 比较。

### 指定截图验证

```bash
./gradlew :app:verifyRoborazziDebug --offline \
  --tests 'com.sam.pidash.ui.live.WorkflowCardTest' \
  --tests 'com.sam.pidash.ui.live.WorkStatusStripTest'
```

**BUILD FAILED，30 tests / 2 failures / 0 errors / 0 skipped**：28 通过，以下 2 失败，均落在 `WorkflowCardTest.kt:345` 的 `captureScreenRoboImage`：

- `unanchoredCompletionStaysBetweenMessagesAndOpensItsWorkId`：`conversation-completion-card.png` changed，15,841/1,152,000 像素，1.375%。
- `unanchoredCompletionDarkScreenshot`：`conversation-completion-card-dark.png` changed，16,082/1,152,000 像素，1.396%。

其余 **9 张新 PNG 零像素差异**。当时证据位于 `app/build/test-results/roborazzi/results/*conversation-completion-card*.json`，比较图为 `app/build/outputs/roborazzi/conversation-completion-card{,-dark}_compare.png`；后续并行测试可能清理这些 build 产物。

这 2 个失败归为**并行会话影响**：compare 图的差异仅覆盖“完成前/完成后”消息及其菜单的位置/形状，中间 `WorkCompletionCard` 的 title、正文、kind 和状态一致。其 fixture 使用普通 assistant message（`WorkflowCardTest.kt:253-276`），并行源码/测试的 mtime 晚于新基线。未重录基线。

按用户给定命令只执行 targeted verify；未另跑全量 Roborazzi，也未运行 record。

## 8. 新增 PNG 人工目视

已逐张查看 11 张新 PNG，并与 `docs/workflow-display-mock.png` 对照：

- `conversation-workflow-{running,completed,failed}{,-dark}.png`：整体边框、状态 glyph、分段进度、真实失败文案、明暗配色与 mock 方向一致，无卡片互相重叠或文字截断。**完成态两张仍展示运行阶段和蓝色当前段，是上述本功能缺陷，不是渲染异常。**
- `conversation-completion-card{,-dark}.png`：卡片确实位于“完成前/完成后”之间，标题、两行内正文与 meta 清晰，无重叠/截断。并行消息菜单可见，不影响卡片本身。
- `work-status-strip.png`、`work-status-strip-pending.png`、`work-status-strip-dark.png`：均为单行薄条，主文案、trailing 与箭头清楚，无重叠/截断，和 mock 方向一致。

## 问题清单

### 本功能缺陷（修复后再通过）

1. **完成态未原地收成摘要**：仍显示全部阶段、运行色/呼吸点；`WorkflowCard.kt:120-131,184-220`，两张完成态 PNG 可直接复现。
2. **同 workflowId 多启动可错挂到第一条启动行**：`ConversationTimeline.kt:254-263` 的 workflowId fallback 使用 `indexOfFirst`；需补最近启动/无法确定时独立 completion 的回归测试。
3. **较早 completion 点击后结果在 sheet 丢失**：transcript 可显示，但 sheet 数据被 limit=5 截断，且只传 workId；`LiveFeatures.kt:408,828-844`、`LiveSessionScreen.kt:1548-1551,1728-1746`。

### 并行会话影响（不计本功能缺陷）

1. targeted Roborazzi 的 2 个 completion 截图差异，来自普通 assistant 消息菜单/布局；`NativeTranscriptCards.kt` 与 10 张既有基线属并行范围，证据见第 7 项。本复核未把它算作本功能失败，也未重录。

### 建议非阻塞

1. 清理旧尾部工作行遗留的 `LiveWorkSummary.primaryLine/latestResult/focusFailed` 与 `WORK_RESULT_EXCERPT`（`WorkSummarySheet.kt:96,123,148,158-170,197-200`）：主代码已无消费者，只剩旧测试 `WorkSummarySheetTest.kt:145-146` 在测这些死投影。`WorkSummaryTitle` 和 `WorkResultSectionTitle` 是现有 sheet/状态条仍在使用的活代码，应保留。
2. 加强完成态、重复 workflowId、老 completion 点击的测试，避免仅靠截图确认“完成”标题却漏掉仍在运行的子状态。

## 复核范围说明

本次只写入 `docs/workflow-display-review.md`。Gradle 仅产生正常 `app/build` 输出；没有源码、测试、截图、mock、计划文档、依赖或版本号写入。
