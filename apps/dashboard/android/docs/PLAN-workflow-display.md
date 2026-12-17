# Workflow 展示改版计划（Workflow display reform）

用户反馈 workflow 会堆在会话最底部（输入框上方的「子 Agent / 工作流」尾部摘要卡），体验差。
已确认的视觉方向见 `docs/workflow-display-mock.html` / `.png`（四块对照 + 设计要点）。目标：

1. workflow 在发起它的调用处用一张**原位卡片**走到底：运行中显示阶段进度条与阶段/任务状态，
   完成后原地收成结果摘要（一行正文 + 阶段/任务元信息），失败显示真实失败任务与错误文案。
2. 没有调用锚点的工作（从 Workbench 面板启动，或时间线里没有对应 `subagent_workflow` /
   `subagent_start` 调用）不再漂到列表末尾，而是在 `subagent-workbench-completion`
   记录在 transcript 中的**真实位置**渲染内联完成卡片。
3. 删除会话尾部的 `WorkSummaryRow`（含「N 项结果记录」）；输入框上方只保留一条薄状态条
   `WorkStatusStrip`，仅在存在运行中或待处理工作时出现，点击打开现有只读汇总 sheet，
   全部结束即消失。
4. 沿用现有 token / 图标 / 文案 / TalkBack 语义规则，不新增依赖；测试与截图基线按新行为
   诚实更新（不弱化断言、不盲目覆盖截图）。

## 现状关键点（HEAD 4d463053b）

- `ConversationTimeline.kt`
  - `groupConversation(items, workflows, backgroundTasks, agents)` 生成 `ConversationRow`
    （Message / Thinking / Workflow / BackgroundTask / Agent / Tools）。
  - `ConversationTimeline` 末尾 tail item 中在 `showWorkSummary` 时渲染
    `WorkSummaryRow`（`WorkSummarySheet.kt`），即底部卡片来源。
  - `workOutsideTimelineRows` / `workWithoutWorkflows` / `workOutsideTimeline` 只为该尾部
    摘要与 `conversationItemCount` 服务。
  - `ConversationWorkflowRow` 目前是单行：glyph + 标题 + `工作流 · 状态 · progressLabel` + chevron，
    tag `WorkflowRowTag` / `WorkflowRowRunningTag`，点击打开 `WorkflowDetailSheet`。
  - `conversationItemCount(rows, work, tail, history, background)` 带 `work` 参数。
- `LiveProtocol.kt: projectLiveTimeline(detail)` 目前**忽略** `custom_message`
  （completion 只经 `LiveFeatures.workCompletions()` 汇总到 `work.completions`）。
- `LiveFeatures.kt`：`LiveWorkCompletion(workId, kind, status, sessionId, runId, output)`，
  `workflowId` 字段（extension 已发送）目前被丢弃；`LIVE_COMPLETION_LIMIT = 5` 仅约束 sheet 列表。
- `LiveSessionScreen.kt`：`conversationTail` 不含 work；`visibleWork` / `workStale` 传给
  `ConversationTimeline`；菜单项「子 Agent / 工作流…」与 `subagentSelected` 打开
  `SubagentWorkflowDialog`（= `WorkSummarySheet`）。bottomBar 里 `ComposerPill` 上方依次有
  错误、排队、审批、投递方式等。
- 相关测试：`ConversationTimelineTest.kt`、`ConversationTailTest.kt`、
  `ConversationVisualStyleTest.kt`、`WorkSummarySheetTest.kt`、
  `data/remote/LiveProtocolTest.kt`、`data/remote/LiveFeaturesCompletionTest.kt`、
  `ui/live/LiveWorkStatusBarScreenshotTest.kt`。

## 分步任务

### Stage 1 — 完成记录投影（data/model）

产出：completion 以真实位置进入 `projectLiveTimeline`，供后续按行分组。

- 把 `LiveWorkCompletion` 移到 `domain.model`（`LiveModels.kt` 附近），补 `workflowId: String? = null`；
  更新所有引用（`LiveFeatures.kt`、`WorkSummarySheet.kt`、测试等）。`workCompletions` 与
  fallback 路径读取/补全 `workflowId`（fallback 在 `kind == "workflow"` 时用 `workflowByWorkId[id] ?: id`）。
- `LiveTimelineItem` 新增 `completion: LiveWorkCompletion? = null`（默认值，避免改动 54 处构造）。
- `projectLiveTimeline` 新增分支：`type == "custom_message"` 且 payload 为
  `subagent-workbench-completion`（复用/共享 `completionPayload` 的嵌套 `data` 与旧顶层两种形状）时，
  在该 entry 的真实位置产出一条 `role = "completion"` 的 `LiveTimelineItem`：
  - `id` 稳定、唯一（含 workId 与来源 sequence/index，重复投影同输入必须同 id；同一 workId 的两条不同
    entry 必须不同 id，便于分组层取最新一条）；
  - `text` 为 completion 正文（`content` 优先，其次 `details.output/result/error`，无正文为空白；
    走现有 `preview()` 截断规则）；
  - `timestamp` 取 entry/data/message 实际时间；`status = "done"`、`isError = false`；
  - `completion` 字段携带 workId/kind/status/workflowId/sessionId/runId/output；
  - 非 completion 的 `custom_message` 继续忽略。
- 消费方防护：
  - `groupActivityDetail`（`ActivityDetailGrouping.kt`）不把 completion item 当成消息行（旧详情页
    不渲染原始 completion 文本）。
  - `wholeMessageText` / `wholeActivityText`（`WholeMessageText.kt`）不导出 completion item。
- 测试：`LiveProtocolTest` 覆盖嵌套/旧顶层形状、位置保持（两条消息之间的 completion）、无正文、
  截断、重复 workId 的不同 id、非 completion custom_message 忽略；`LiveFeaturesCompletionTest` 覆盖
  `workflowId` 透传；为 `groupActivityDetail`/`wholeActivityText` 增加忽略 completion 的用例。

### Stage 2 — 时间线分组、原位卡片、内联完成卡片、删除尾部摘要

产出：用户截图中的底部「子 Agent / 工作流」卡片彻底消失；workflow 原位卡片升级；无锚点工作在
completion 的真实位置显示内联完成卡片。

- 分组（`groupConversation`）：
  - 新增 `ConversationRow.Completion(item, completion, label, absorbedBy?)`（命名可微调）：
    `items` 中 `role == "completion"` 的条目光进来，`label` 从传入的 `workflows`/`agents` 精确匹配
    （`completion.workflowId == workflow.id`，或 `workId` 等于 workflow id / 任一 `launch.workId`；
    agent 用 `agent.id == workId`），查不到则为 null（UI 退回显示 workId）。
  - 若 completion 能对应到本次投影里真实存在的 `ConversationRow.Workflow`（按上述精确规则）或
    `ConversationRow.Agent`（`agent.id == completion.workId` 且该 agent 行存在），则该 completion
    被吸收：不另发 `Completion` 行，并把 completion 挂到对应的 `Workflow` 行（供已完成摘要）/
    Agent 行（无需新增展示亦可，但保留字段或核对行为一致）。
  - 同一 workId 多条 completion 且未被吸收时：只保留 transcript 顺序中的最后一条为 `Completion`
    行（更早的丢弃）。
  - `ConversationRow.Workflow` 增加 `completion: LiveWorkCompletion?`（被吸收的那条）。
  - 删除尾部 `WorkSummaryRow`（composable 一并删除，不留死代码），删除
    `WorkSummaryRowTag` / `WorkSummaryRunningTag`；`ConversationTimeline` 不再绘制任何底部工作摘要，
    tail 只包含 `statusLine` / `background` / `proofJobs`。
  - 清理只为旧尾部摘要服务的函数与参数（`workOutsideTimelineRows`、`workWithoutWorkflows`、
    `workOutsideTimeline` 若无调用则删除；`conversationItemCount` 去掉 `work` 参数，
    `ConversationTimeline` 去掉 `work` 参数；`workStale` 保留给原位卡片的 stale 状态）。
    同步更新 `LiveSessionScreen` 的调用（最小改动，输入框上方状态条由 Stage 3 负责）以及
    `ConversationStatus.kt` 等处的过时注释。
  - 新增参数 `onOpenCompletion: (String) -> Unit = {}`（Screen 中映射到
    `subagentSelected = workId; showSubagentWorkflow = true`，复用现有只读 sheet）。
- 原位 workflow 卡片（替换 `ConversationWorkflowRow` 的单行形态，可新文件如
  `ui/live/WorkflowCard.kt`）：
  - 有边框卡片（`Radii.card` + 发丝边框 `Tints.Hairline` / `scheme.outline`，失败态用
    `errorContainer.copy(alpha = Tints.*)` 或等价 token 表达，不写颜色字面量）。
  - 头部：状态 glyph（失败 `FailureGlyph`；活跃且非 stale `PulsingDot` 带 `WorkflowRowRunningTag`；
    paused/非活跃 stale 用 `StatusDot`；否则 `SuccessGlyph`）+ 标题（SemiBold，失败用 error）+
    状态词（`liveWorkStatusLabel`，stale 用 `workflowTimelineStatus`/“上次同步”）+ 右箭头。
  - 进度条：`stageCount > 0` 时按阶段分段绘制（已完成段成功色、当前段主题色、失败段错误色、其余
    中性色，全部用 scheme token；Canvas 或 Row 均可，高度 3dp 左右）。
  - 阶段行：`workflow.stages` 非空时展示（最多 4 行，超过显示 `还有 N 个阶段` 的真实计数）；
    每行 glyph（完成 check / 失败 cross / 当前运行呼吸点或主题色点 / 其余中性点）+ 阶段名 +
    尾部任务计数（`${stage.tasks.size} 项` 或 `任务 x/y`，只来自真实字段）。`stages` 为空但
    `progressLabel` 非空时保留 `workflow.progressLabel` 文案行。
  - 失败说明：取 `stages` 中第一个 `hasFailed` 任务的 `error`（`错误：$error`）或失败任务名，
    error 色；不编造建议。
  - 已完成：若 `row.completion?.output` 非空，在原位显示一行/两行结果摘要（空白行折叠，
    `maxLines = 2`，`TextOverflow.Ellipsis`）；无正文不显示假结果。
  - stale：底部 caption `上次同步 · 只读`，无呼吸动画；运行时的“只读”语义不变。
  - 保留语义与测试钩子：`Modifier.testTag(WorkflowRowTag)`、`clickable(... onClickLabel =
    "查看工作流 ${workflow.label}")`、合并 semantics 的 `contentDescription` 必须以
    `"查看工作流详情：${workflow.label}"` 开头，包含 `"调用 ${launch.toolCallId}"`、状态、
    `progressLabel`、stale 的 `"只读"`；stale 状态文案保留
    `"上次同步：运行中（状态可能已变化）"` 形态；点击打开 `WorkflowDetailSheet` 不变，最小可点高度 48dp。
  - 所有视觉值用现有 tokens：`PiType`、`Spacing`、`Radii`、`Tints`；禁止 `Color(0x...)` 与
    文本字符箭头（`›` 等），箭头用 `Icons.AutoMirrored.Filled.KeyboardArrowRight`。
- 内联完成卡片（`ConversationRow.Completion`，可新文件 `ui/live/WorkCompletionCard.kt`）：
  - 放在 transcript 的真实行位置（`LazyColumn` row 渲染点），不是底部。
  - 结构参考 mock：头部（成功 `SuccessGlyph` 中性色 / 失败 `FailureGlyph` + 标题（label ?: workId）
    + 状态词 error 或成功色 + 右箭头）+ 正文（`completion.output` 非空时展示，最多 2 行省略；
    为空时 caption `WorkOutputMissing`）+ meta caption（`kind` 映射 `"workflow" -> "工作流"`、
    `"agent" -> "子 Agent"`，有 `sessionId`/`runId` 时可附但最多一行）。
  - 点击调用 `onOpenCompletion(completion.workId)`；最小 48dp；tag
    `CompletionCardTag = "conversation-completion-card"`；合并 semantics 的 contentDescription
    包含 `"查看工作结果：$title"`、状态词、正文摘要（如有）。
  - 保持 `LazyColumn` key 规则：`conversationRowKeys` 为 Completion 增加稳定 key（基于 item.id）。
- 测试（`ConversationTimelineTest` / `ConversationTailTest` / `ConversationVisualStyleTest` 及可新增
  `WorkCardTest` 等）：
  - 旧断言按新行为重写：任何 work 快照（仅 agents、仅 workflows、混合、stale、仅 completions）
    下尾部都不再出现 `WorkSummaryRow`/`WorkSummaryTitle`，item 数永远 = rows + tail(0/1) +
    history(0/1)；`conversationItemCount` 新签名与列表一致。
  - 原位 workflow 卡片：运行中（阶段行/进度/呼吸 tag）、已完成（吸收 completion 后显示结果摘要、
    无 completion 不显示假正文）、失败（失败任务错误文案 + `FailureGlyphTag`）、stale（无呼吸、
    `上次同步 · 只读`）、阶段超 4 行的截断计数、点击打开 `WorkflowDetailSheet`。
  - 内联完成卡片：真实位置（两条消息之间）、点击 `onOpenCompletion` 收到 workId、失败态 glyph/
    状态色语义、无正文明示 `WorkOutputMissing`、同 workId 多次完成只显示最后一条、被锚定持有时
    不重复出现、无锚点 agent 完成记录也在其位置显示。
  - 旧截图基线若因新卡片变化，逐张确认属于预期改动后再重录；为运行中/已完成/失败的原位卡片与
    内联完成卡片新增截图基线（light + dark + large font 视情况），先 `-Proborazzi.test.record=true`
    后不带 record 验证。

### Stage 3 — 输入框上方薄状态条

产出：`WorkStatusStrip`（新文件 `ui/live/WorkStatusStrip.kt`，一个概念）与 `LiveSessionScreen` 接线。

- 纯函数模型（可测试）：`internal fun workStatusStrip(work: LiveSubagentWorkflow?, stale: Boolean): WorkStatusStripModel?`
  - 返回 null：`work == null`、`stale == true`、或无运行中/待处理（`liveWorkSummary` 的
    `running == 0 && pending == 0`，仅已完成记录同样为 null）。
  - 依据 `liveWorkSummary(work)` 的真实计数与 `runningItems`/`pendingItems`（含 label/progress/failed）：
    - 仅运行中：可见主文案 = 焦点 label +（`running > 1` 时 ` 等 N 项`）+（首个焦点 progress 非空时
      ` · $progress`），例如 `发布检查 · 阶段 2/3 · 任务 4/7 完成`；无 trailing。
    - 存在待处理（失败/需处理优先）：可见主文案 = `${pending} 项待处理` +
      若存在失败项 ` · ${失败项.label}失败`（否则若非失败待处理且 pending==1 可显示其 label + `待处理`）；
      trailing（有运行中时）= `${running} 项进行中`；失败使主文案用 error 色。
    - TalkBack 描述总是包含状态词（运行中 / 待处理 / 失败）与聚合计数，以及前缀
      `"查看$WorkSummaryTitle"`；取消时点语义 `onClickLabel = "查看$WorkSummaryTitle"`。
  - 组件 `WorkStatusStrip(model, onOpen, modifier)`：
    - 高度至少 48dp（可点目标），单行 `PiType.caption`，无背景或轻量（贴合 mock 的薄状态条观感），
      主文案用 `buildAnnotatedString` 让焦点 label 加粗（SemiBold）；超长 ellipsis（maxLines = 1），
      trailing 固定不折行。
    - glyph：仅运行中 → `PulsingDot(scheme.primary)` 带 tag `WorkStatusStripRunningTag`；
      有待处理且存在失败 → `FailureGlyph()`；待处理无失败 → `StatusDot(scheme.error)`。
    - 右箭头用 `Icons.AutoMirrored.Filled.KeyboardArrowRight`（禁止文本箭头）。
    - tag `WorkStatusStripTag = "work-status-strip"`。
- `LiveSessionScreen.bottomBar`：在 `ComposerPill` 上方（投递方式文案之后）渲染该状态条（仅当
  `workStatusStrip(visibleWork, workStale)` 非空）；点击 `subagentSelected = null;
  showSubagentWorkflow = true` 打开现有只读 sheet。不改变其它 bottomBar 元素顺序与行为。
  菜单项「子 Agent / 工作流…」保持可打开 sheet。
- 测试（新 `ui/live/WorkStatusStripTest.kt`）：
  - 纯函数：空/空快照/仅完成/stale 返回 null；仅运行中（单个带进度、多个 `等 N 项`）；
    待处理失败（主文案 error 语义 + trailing 运行中）；待处理非失败；description 含状态词与计数。
  - Compose：可见文案、加粗 span（如可断言）、点击回调、`assertHeightIsAtLeast(48.dp)`、
    运行中 `WorkStatusStripRunningTag` 存在、待处理时不出现呼吸点且失败时 `FailureGlyphTag` 存在。
  - 截图基线：`work-status-strip.png` / `work-status-strip-dark.png`（新增，record 后 verify）。
  - 现有 `LiveWorkStatusBarTest` / `LiveWorkStatusBarScreenshotTest` 不相关，保持通过。

### Stage 4 — 独立复核 + 全量验证

- 由独立 review 子代理（不改代码）核对：
  - 计划与 mock 的四条设计要点是否落地（原位卡片、无锚点内联完成、薄状态条、尾部无卡片）；
  - 旧测试改动是否诚实（没有删断言换通过）、新增测试是否覆盖各状态与边界；
  - 是否误改无关文件（尤其未跟踪的 `docs/workflow-display-mock.*` 应保持原样）；
  - 设计 token 规则（`DesignTokenGuardTest`）、无新增依赖、无颜色字面量、无文本箭头。
- 全量验证（Android 模块）：
  ```bash
  cd apps/dashboard/android
  export JAVA_HOME=/home/tsien/devtools/jdk-17 ANDROID_HOME=/home/tsien/Android/Sdk
  ./gradlew :app:testDebugUnitTest --offline --rerun-tasks
  ./gradlew :app:assembleDebug --offline
  ./gradlew :app:verifyRoborazziDebug --offline
  ```
  期望：0 failures / 0 errors / 0 skipped；APK 构建成功；截图验证通过（只包含预期的新基线/更新基线）。
- 结果记录到 `docs/workflow-display-result.md`（路径、命令、测试计数、截图清单、遗留说明）。
