# 子代理/工作流摘要行与只读弹层 — 编译已验证，测试未写

## 本次 run 已验证

环境：`JAVA_HOME=$JAVA_HOME`、`ANDROID_HOME=$ANDROID_HOME`。

```
cd apps/dashboard/android
export JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME
export PATH=$JAVA_HOME/bin:$PATH
./gradlew :app:compileDebugKotlin --offline
```
结果：**BUILD SUCCESSFUL in 1m 3s**（15 tasks, 1 executed）。唯一相关告警：
`ConversationTimeline.kt:260:32 Condition is always 'true'`（`if (showWorkSummary && work != null)`，
`showWorkSummary` 已含 `work != null`；纯样式，未改）。

已合入的最新单对话流改造（另一任务，未改动）：
- `ConversationTimeline.kt`（未跟踪新文件）已是唯一时间线，带 `work` / `workStale` 参数，
  `WorkSummaryKey = "conv-work-summary"` 作为列表第一项；
- `LiveSessionScreen.kt` 已移除 `viewMode` / `SegmentedTabs` / `ActivityDetailDialog`，改由
  `ConversationTimeline(work = visibleWork, workStale = workStale)` 渲染，`ConversationStatus.kt` 承载
  底部状态尾巴；菜单入口仍走 `SubagentWorkflowDialog(work = visibleWork ?: subagentWorkList, stale = !workState.isLive)`。
- 保留约定：`ShownOnlyWhenRecordsExist`（`liveWorkSummary().hasAny` 为 false 时不渲染行）；
  `workStale = visibleWork != null && !workState.isLive`（cached/reconnecting 不下沉为 null，因为
  `liveWorkState` 已经把 stale 快照过滤成 null，`visibleWork` 只在 live 时非空 —— 两者一致）。

## 待修的确定缺陷（completion 过滤）

`WorkSummarySheet.kt` 里：

```kotlin
val listed = ... // agents + workflows ids
val completions = work.completions.filterNot { it.workId in listed }
```

问题：**有真实 output 的 completion 只要对应 job 仍在快照列表里就被整行隐藏**，正文被当成去重项删掉。
要求：结果正文必须展示，列表状态只负责状态计数。修法：不要按 `workId` 删行；
`liveWorkSummary().completed` 的计数口径保持“列表内已 settled 记录 + 未被列出的 completion”，
弹层「已完成的工作」区改为列出全部 `work.completions`（同一 job 可同时在上面状态行出现），
或至少保留 `output != null` 的行并标明“任务仍在列表中”。修完 `WorkSummarySheet` 后重跑编译与测试。

## 待修的数据形状不匹配（重要，未验证）

`LiveFeatures.workCompletions()` 读的是条目顶层 `customType` / `details`：

```kotlin
if (entry.str("type") != "custom_message") ...
if (entry.str("customType") != "subagent-workbench-completion") ...
val details = entry["details"] as? JsonObject
```

但 `pi-tsien-live-session/src/projector.ts:135` 产出的形状是嵌套的：

```json
{"type":"custom_message","data":{"customType":..., "content":..., "display":true, "details":{...}}}
```

而且 projector 只投影 `display === true` 的 `custom_message`，而 workbench 的
`subagent-workbench-completion` 用 `display: false` 发送（`pi-tsien-subagent-workbench/src/index.ts`
`deliverPendingCompletions`）——所以 live 投影路径下 completion 记录**根本不会出现**。
（`fallbackBackgroundSnapshot` 里同样的顶层读法也是既有代码，同样读不到。）

结论：要么读 `entry["data"]` 下的字段（与 `message_end` 的 `data.message` 一致），
要么这条路只能通过 `subagent_results` 工具结果的 `details` 拿到状态与正文；
无论走哪条，都**不能伪造正文**，没有正文就显示 `WorkOutputMissing`。

## 未完成

- `app/src/test/java/com/sam/pidash/ui/live/WorkSummarySheetTest.kt` 未写。拟覆盖：
  真实字段（label/status/id/阶段与任务计数）、空输出显示「接口未提供输出正文」且不伪造、
  状态计数（running/pending/completed 与状态栏一致）、摘要开关（无记录不占空间，
  `hasAny == false` 时不渲染 `WorkSummaryKey`）、stale 文案「上次同步 · 只读」+
  状态更新不自动关闭弹层、48dp、`fontScale = 2f` 大字体、暗色截图
  （`captureScreenRoboImage`，因为 `ModalBottomSheet` 在独立窗口，参考 `StepListSheetTest`、
  `LiveWorkStatusBarScreenshotTest`）。
- `app/src/test/java/com/sam/pidash/data/remote/LiveFeaturesCompletionTest.kt` 未写（或在
  `LiveFeaturesTest` 追加）：completion 解析/同 workId 覆盖/`LIVE_COMPLETION_LIMIT=5`/
  `pendingCount`、`labelFor`、`hasRecords` 纳入 completions、显式 clear 不复活。
- 未跑：`./gradlew :app:testDebugUnitTest --tests "*WorkSummary*" --tests "*LiveFeatures*" --tests "*ConversationTimeline*"`、
  `./gradlew :app:assembleDebug --offline`。
- 未改版本、未提交、未发布、未跑 `npm test`。

## 新 run 的第一件事

先修 `WorkSummarySheet.kt` 的 `listed` 过滤（展示真实正文，只让计数去重），再写两个测试文件，
然后：

```
cd apps/dashboard/android
export JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME; export PATH=$JAVA_HOME/bin:$PATH
./gradlew :app:compileDebugKotlin --offline
./gradlew :app:testDebugUnitTest --offline --tests "*WorkSummary*" --tests "*LiveFeatures*" --tests "*ConversationTimeline*"
./gradlew :app:assembleDebug --offline
```