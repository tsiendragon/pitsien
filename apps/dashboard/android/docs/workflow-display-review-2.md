# Workflow 展示改版独立复核（Stage 4 第二轮）

复核日期：2026-12-17。工作目录为 `apps/dashboard/android`；只读检查源码、测试、截图与 git 差异，并串行执行用户指定的三条验证命令。未修改源码、测试、截图、mock、计划或依赖，只写入本文件。

## 总结论：**仍需修复（非失败终态分支未完整）**

Stage 4 对上一轮报告的三个具体复现场景均已有真实修复，重复 workflowId 和较早 completion 两项通过；成功完成态、失败态、stale 的代码、测试及 9 张目标 PNG 也符合预期。未发现新增本功能交互回归或测试弱化。

但“非失败终态”集合仍未完整落实：项目明确把 `cancelled`、`canceled`、`interrupted` 视为 settled，卡片却只把映射为“已完成”的状态视作 completed。取消/中断的 workflow 会继续显示阶段条和阶段行，其中 running 阶段仍可呼吸，而不是收成终态摘要。因此不能判定全部通过。

另有 2 个 targeted Roborazzi 失败与上一轮相同，仅为并行普通消息布局影响；不计本功能缺陷。`LiveWorkSummary.focus` 仍无消费者，是非阻塞清理遗漏。

## 1. 缺陷 1：完成态收成摘要——**部分修复，仍有边界缺陷**

### 已到位

- `WorkflowCard.kt:62-64` 先合成 workflow/completion 的失败状态，再将非失败且 `liveWorkStatusLabel(...) == "已完成"` 的记录标为 completed。`WorkflowCard.kt:126-161` 将整个阶段条、阶段行、失败说明包在 `if (!completed)` 内；`WorkflowCard.kt:164-181` 只另画真实输出（`maxLines = 2`）与真实 `progressLabel`。空白输出由 `WorkCompletionCard.kt:37-38` 的 excerpt 投影过滤，因此不会显示 `WorkOutputMissing` 或编造正文。
- 失败优先级高于 completed（`WorkflowCard.kt:62-63`）；`workflowFailureExplanation` 优先读取真实失败任务 error，再退回任务名（`WorkflowCard.kt:185-189`）。失败时阶段行 `animate = !stale && !failed`（`WorkflowCard.kt:134`），头部也没有运行分支；运行态保留 `WorkflowRowRunningTag`，paused/stale 不呼吸（`WorkflowCard.kt:96-103,218-234`）。
- stale 的完成态仍使用同一 completed 分支，并在 `WorkflowCard.kt:182-187` 显示“上次同步 · 只读”。
- `LiveFeatures.kt:272` 的完成集合含 `skipped`，`LiveFeatures.kt:456-468` 也已把它映射为“已完成”，与成功完成集合一致。
- 测试没有靠删关键约束换通过：`largeFontKeepsTheOriginalCardAndCompletionReadable` 在 200% 字体下先断言运行阶段，再断言完成摘要、真实 meta、阶段名/阶段条/运行 tag/重复 Completion 均消失（`WorkflowCardTest.kt:138-165`）。完成 light/dark 用例保留输出或“不假造输出”、真实 meta 和无阶段断言（`:188-214`）；失败、stale、completed stale 分别位于 `:217-242,338-346`。运行态仍明确断言阶段与呼吸点（`:168-179`）。这些断言是诚实且有效的。

### 仍需修复

- `LiveFeatures.kt:350-352` 定义 settled = 完成集合 + `failed/failure/error/cancelled/canceled/interrupted`；`WorkSummarySheet.kt:80-82` 的 settled 集也含取消状态。可是 `WorkflowCard.kt:63` 仅接受“已完成”映射，`cancelled/canceled/interrupted` 会进入 `!completed` 阶段区域；其 stage 的 running 状态又可在 `WorkflowCard.kt:134,232` 产生 `PulsingDot`。这不符合“非失败终态收摘要、终态无呼吸点”。现有 19 个 `WorkflowCardTest` 未覆盖这些终态；应统一终态判断并补取消/中断回归测试。

## 2. 缺陷 2：重复 workflowId 不错挂——**通过**

- `absorbConversationCompletions` 在 `ConversationTimeline.kt:242-269` 只对非空、非空白 workId 查找锚点；Agent 仅匹配 `row.agent.id == workId`，workflow 仅匹配 `row.launch.workId == workId`（`:254-262`）。旧 workflowId 宽泛回退已经删除。
- 未知或空 workId 进入 `unanchored`，`ConversationTimeline.kt:264-267` 仍用 remove + put 保留同 workId 最新记录；`:271-296` 保留独立 `ConversationRow.Completion`、原 transcript item 与真实位置排序。label 仍只从 agent/workflow/launch/workflowId 的明确字段读取（`:300-314`），没有标题、时间或位置猜测。
- `repeatedWorkflowLaunchesNeverGuessAnAnchorFromWorkflowId` 同时覆盖未知 workId 在两次同 workflowId 启动之后保持独立、位置/label 正确，以及精确 `work-new` 只吸收第二次启动（`WorkflowCardTest.kt:301-335`）。同 workId 最新记录及位置、agent label/吸收、无锚 workflow label 分别由 `WorkflowCardTest.kt:348-364,366-387,390-398` 保留约束。

## 3. 缺陷 3：较早 completion 点击后可在 sheet 看到——**通过**

- `WorkCompletionCard.kt:35-38,76-79` 的回调传整个 `LiveWorkCompletion`；`ConversationTimeline.kt:441-443,583-586` 保持该类型并把 row 直接交给卡片。
- `LiveSessionScreen.kt:203-204` 保存独立 `selectedCompletion`。completion 点击设置完整对象及 workId（`:1557-1561`）；Agent（`:1552-1555`）、状态条（`:1322-1325`）、菜单（`:977-982`）均清除 completion 选择；sheet dismiss 同时清除两个选择状态（`:1736-1747`）。入口间没有复用上一条 completion。
- `focusedWork` 在无选中时直接返回原 work，其它入口筛选行为不变（`WorkSummarySheet.kt:171-175`）；completion 选中时优先使用点击对象，并在最近 5 条快照之外补入列表（`:177-198`）。
- `WorkSummarySheetTest.kt:149-168` 构造 6 条、快照只留 `takeLast(5)`，断言最早点击对象进入 focused 列表，并在真实 Compose sheet 滚动读取其正文；`:170-176` 约束无 completion 选择时 Agent 和 completion 的原过滤不退化。

### 死代码检查

- 全 `app/src` 搜索 `primaryLine`、`latestResult`、`focusFailed`、`WORK_RESULT_EXCERPT`：**零命中**。
- `parts` 由 `headline` 使用（`WorkSummarySheet.kt:126-133`），`headline` 用于 sheet 副标题（`:244`）；`runningItems/pendingItems` 用于状态条焦点（`WorkStatusStrip.kt:61-70`），均仍有用途。
- **建议清理**：`LiveWorkSummary.focus`（`WorkSummarySheet.kt:136`）没有消费者。`ConversationStatus.kt:112` 的 `focus` 属于另一类型后台摘要，不是此字段的消费者。

## 4. 规则、回归与改动边界——**本功能规则通过；并行影响单列**

- `DesignTokenGuardTest.kt:33-97` 覆盖 `MaterialTheme.typography`、非 theme 颜色字面量、非 Tints 的指定 scheme alpha、文本 chevron、sheet radius 与 fontSize；本次指定运行 6 项全通过。新增卡片使用 PiType/Tints/Radii 和 AutoMirrored 图标，未发现违规字面量。
- `app/build.gradle.kts`、根构建脚本、`settings.gradle.kts`、`gradle/` 均无工作树改动；无新增依赖。
- 指定测试文件未见 `@Ignore`，本功能新增断言见上；已有文件 diff 中没有以删除运行/失败/位置/点击关键断言换取通过的迹象。`ConversationTimelineTest.kt` 的并行消息菜单测试不在本功能评价范围。
- `git diff --stat` 的 tracked 截图为且仅为用户指定的 10 张并行 `conversation-history-*` / `conversation-timeline*` / `conversation-message-expand-large-font.png`。新 PNG 恰为 6 张 `conversation-workflow-*`、2 张 `conversation-completion-card*`、3 张 `work-status-strip*`，均在本功能允许清单内。`NativeTranscriptCards.kt` 与并行测试虽仍在工作树中，本功能 Stage 4 记录未触碰它们；本复核也没有修改或评判其布局正确性。

## 5. 实际验证

环境：

```bash
cd /home/tsien/repos/pitsien/apps/dashboard/android
export JAVA_HOME=/home/tsien/devtools/jdk-17 ANDROID_HOME=/home/tsien/Android/Sdk
```

### 编译

```bash
./gradlew :app:compileDebugKotlin --offline
```

**BUILD SUCCESSFUL**；15 actionable tasks，全部 up-to-date。

### 指定单元测试

```bash
./gradlew :app:testDebugUnitTest --offline \
  --tests 'com.sam.pidash.ui.live.WorkflowCardTest' --tests 'com.sam.pidash.ui.live.WorkStatusStripTest' \
  --tests 'com.sam.pidash.ui.live.WorkSummarySheetTest' --tests 'com.sam.pidash.ConversationTailTest' \
  --tests 'com.sam.pidash.ConversationTimelineTest' --tests 'com.sam.pidash.ConversationVisualStyleTest' \
  --tests 'com.sam.pidash.DesignTokenGuardTest' --tests 'com.sam.pidash.data.remote.LiveProtocolTest' \
  --tests 'com.sam.pidash.data.remote.LiveFeaturesCompletionTest' --tests 'com.sam.pidash.domain.model.ActivityDetailGroupingTest' \
  --tests 'com.sam.pidash.domain.model.WholeMessageTextTest'
```

**BUILD SUCCESSFUL，178 tests / 0 failures / 0 errors / 0 skipped**。XML 计数：WorkflowCard 19 + WorkStatusStrip 13 + WorkSummarySheet 9 + ConversationTail 23 + ConversationTimeline 48 + ConversationVisualStyle 5 + DesignTokenGuard 6 + LiveProtocol 27 + LiveFeaturesCompletion 14 + ActivityDetailGrouping 5 + WholeMessageText 9 = 178。

说明：在 targeted verify 之后为保存独立 XML 计数，串行重跑了同一单元测试命令，结果仍全部通过。未使用 `--rerun-tasks`、record 或 clean。

### 指定 targeted Roborazzi

```bash
./gradlew :app:verifyRoborazziDebug --offline \
  --tests 'com.sam.pidash.ui.live.WorkflowCardTest' \
  --tests 'com.sam.pidash.ui.live.WorkStatusStripTest'
```

**BUILD FAILED，32 tests / 2 failures / 0 errors / 0 skipped**；30 通过，2 失败均为 `captureScreenRoboImage`（`WorkflowCardTest.kt:405`）的截图比较：

| 用例 | PNG | Roborazzi diff_percentage | 结论 |
|---|---|---:|---|
| `unanchoredCompletionStaysBetweenMessagesAndOpensItsRecord` | `conversation-completion-card.png` | 0.015144098（1.5144098%） | 并行消息布局 |
| `unanchoredCompletionDarkScreenshot` | `conversation-completion-card-dark.png` | 0.015368924（1.5368924%） | 并行消息布局 |

其余 **9 张截图 unchanged**：6 张 workflow 与 3 张 strip 全部通过。证据：`app/build/test-results/roborazzi/results/`；比较图和实际图：`app/build/outputs/roborazzi/conversation-completion-card{,-dark}_{compare,actual}.png`。

人工查看两张 compare：Reference/New 的“完成前/完成后”普通消息及其菜单行高、位置不同，Diff 同时映出随布局位移的 completion 字形。卡片本身的 title、正文、kind、状态和结构没有变化；没有新增卡片截断、重叠或状态差异。该 fixture 含普通 assistant message，因此归入并行 `NativeTranscriptCards.kt` 布局影响；未重录基线。

### 9 张 PNG 与 mock 目视

已逐张查看 `app/src/test/screenshots/conversation-workflow-{running,completed,failed}{,-dark}.png`、`work-status-strip{,-pending,-dark}.png` 并对照 `docs/workflow-display-mock.png`：

- running：头部、分段进度、真实阶段/任务数和呼吸点符合运行态方向，light/dark 均无重叠或截断。
- completed：light 为头部 + 真实结果 + 阶段/任务 meta；dark 无正文 fixture 为头部 + 真实 meta；两张都没有阶段条、阶段行或呼吸点，符合 mock 的摘要层级。
- failed：保留真实 `POST /api/releases 返回 502` 错误、失败 glyph 与阶段状态，没有运行呼吸点。
- strip：三张均为单行薄条，焦点、聚合计数、失败/运行 glyph 与箭头清楚，符合 mock。

## 问题清单

### 本功能缺陷

1. **取消/中断等非失败 settled 状态未收成摘要，仍可能显示运行阶段和呼吸点。** `WorkflowCard.kt:63,126-161,232` 与 `LiveFeatures.kt:350-352` 的终态定义不一致。需要统一终态判断并增加 `cancelled/canceled/interrupted` 的 Compose 回归测试。

### 并行影响（不计本功能缺陷）

1. targeted Roborazzi 仍有上述 2 个 completion PNG changed，来源是普通消息菜单/行高布局并行变化，卡片本身未变。待并行改动汇合后由对应会话处理基线；本复核未修改截图。

### 建议（非阻塞）

1. 删除已无消费者的 `LiveWorkSummary.focus`（`WorkSummarySheet.kt:136`）；不要误删仍在使用的 `parts/headline/runningItems/pendingItems`。
2. 本功能目前只完成 targeted 验证；待并行会话稳定后再跑全量单测/全量 Roborazzi，避免把并行基线问题混入本功能结论。

## 复核范围说明

本复核只新增 `docs/workflow-display-review-2.md`。Gradle 仅产生正常 `app/build` 输出；未修改任何其它源码、测试、截图、计划、mock、依赖或版本号。
