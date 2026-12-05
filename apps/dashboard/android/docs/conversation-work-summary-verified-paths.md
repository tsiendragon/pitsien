# 子代理/工作流 completion 真实解析 — 源码核实结论（未改代码）

本次 run 只做了源码核实，**未修改任何 Kotlin/TS 文件、未跑编译与测试**。

## 1. `custom_message` 的真实形状（已核实）

`extensions/packages/pi-tsien-live-session/src/projector.ts:139-152`：

```ts
if (source.type === "custom_message" && source.display === true) {
  const projected = sanitizeJson({ customType, content, display: true, details });
  return { type: "custom_message", data: projected.value, ... }
}
```

结论：投影后字段在 `entry["data"]` 下（`data.customType` / `data.content` / `data.details`）。
`LiveFeatures.kt` 现在在 `workCompletions()` 与 `fallbackBackgroundSnapshot()` 里按**顶层**
`customType` / `details` 读，对 live 投影路径读不到。

## 2. 但 live 投影路径下 completion 记录根本不出现（已核实，比"嵌套错位"更严重）

`extensions/packages/pi-tsien-subagent-workbench/src/index.ts:1544-1560`：
`pi.sendMessage({ customType: "subagent-workbench-completion", content: completionSummary(job),
display: false, details: { workId, kind, status, sessionId?, runId?, workflowId? } })`。

projector 只投影 `display === true`，所以 **`display:false` 的 completion 永远不进
`detail.entries`**。改字段读取路径本身并不能让输出正文出现。

`content` 是真实正文：`completionSummary()`（同文件 1389-1406）在 `jobOutput(job)` 存在时返回
`Subagent <kind> <status>: <label> (<workId>). Result is ready...\n<output>`；失败时返回 error/恢复建议；
两者都没有时只有元数据行。因此 `content` 可以当 `completion.output`，且必须"非空才展示"。

## 3. 唯一能拿到状态（但拿不到正文）的真实 fallback（已核实）

`subagent_results` 的 toolResult `details`（index.ts:2310-2340）包含：
`completed: [{ workId, kind, status, failure? }]`、`pending: [{ workId, kind, status }]`、`missing`。
**没有 output/result/error 正文字段**（正文只在 `content[].text` 的工具输出里，且由
`formatJobQuery` 逐行拼接，不是结构化 body）。

所以可行且诚实的口径：
- **状态/计数**：来自 `subagent_results` details（entry 在 `detail.entries` 里，形状是
  `{"type":"message_end","data":{"message":{role:"toolResult",toolName:"subagent_results",details:{...}}}}`）；
- **输出正文**：只有当真拿到 `custom_message` 条目（`data.content` 非空）时才有，
  否则一律 `WorkOutputMissing = "接口未提供输出正文"`；
- 不能宣称"live 会话能看到 completion 正文"——除非同时改 workbench 侧 `display: true`
  （会改变 TUI/上下文可见性，超出本功能范围，需单独评估）。

## 4. WorkSummarySheet 的去重缺陷（未修）

`ui/live/WorkSummarySheet.kt` 里
`val completions = work.completions.filterNot { it.workId in listed }`：
有正文的 completion 只要 job 仍在 agents/workflows 列表就整行被删。
应改为列出**全部** `work.completions`（同 job 可以在上方状态行和下方完成区各出现一次），
只有 `liveWorkSummary().completed` 计数继续去重（`unlistedCompletions` 已实现）。

## 5. 清除快照与弹层存活（已核实机制，未加测试）

- `featureSnapshotEntry()` 取**最后一条** `live_feature_snapshot`；`clearLiveFeature` 发布
  `snapshot: undefined` → `subagentWorkflow()` 返回 null → completions 不会被复活
  （`copy(completions=...)` 只在 snapshot 非空分支执行）。
- `ConversationTimeline.kt:359-365` + `LaunchedEffect(workSummaryOpen, showWorkSummary)`：
  `showWorkSummary = work != null && liveWorkSummary(work).hasAny`，状态更新时弹层保持打开，
  只有记录清空才关闭。

## 6. 下一步（新 run 从这里开始）

1. `LiveFeatures.kt`：`workCompletions()` 读 `entry["data"]` 下的 `customType`/`details`/`content`
   （兼容旧顶层形状），`output = data.content` 或 `details.output/result/error`；
   `fallbackSubagentWorkflow()` 的 `subagent_results` 分支同时生成"无正文"的 completion 行。
2. `WorkSummarySheet.kt`：去掉 `listed` 过滤，只保留计数去重。
3. 新增 `app/src/test/java/com/sam/pidash/ui/live/WorkSummarySheetTest.kt`、
   `app/src/test/java/com/sam/pidash/data/remote/LiveFeaturesCompletionTest.kt`。
4. 跑 `:app:testDebugUnitTest --offline --tests "*WorkSummary*" --tests "*LiveFeatures*" --tests "*ConversationTimeline*"`
   与 `:app:assembleDebug --offline`（JAVA_HOME=$JAVA_HOME，ANDROID_HOME=$ANDROID_HOME）。