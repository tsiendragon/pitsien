# Live 会话单一连续对话视图（移除活动/完整双视图）

目标：Live 会话只有一条连续对话。顶部不再有「活动 / 完整」切换，主 Agent 与后台命令状态
不再常驻顶栏，而是作为对话末尾的真实状态行与摘要卡出现；详情仍从步骤下钻。

## 页面结构

1. 顶栏只保留返回、标题/项目副行、窄屏折叠的「重载 / 重启」、菜单。菜单里不再有视图切换项。
2. 正文只有 `ConversationTimeline`（`groupConversation` 顺序：用户气泡、无卡片正文、连续工具一条灰色摘要）；
   不再有 `viewMode` 分支、旧「本轮活动卡」列表与「完整记录」`LazyColumn`。
3. 对话末尾（由列表追加的真实行，不是悬浮控件）：
   - **状态行**：仅在会话内没有可见的 running 工具摘要时显示 `runningOperationStatus`/`operationLabel`
     的真实文案（正在思考…／正在执行命令：…），避免与进行中的工具摘要重复。
   - **后台摘要卡**：来自真实 `backgroundSnapshot`。运行中显示真实个数并可点进 `BackgroundCommandsDialog`；
     结束后显示真实完成/失败（含已取消/超时/出错）并可直接查看输出尾部；断连/缓存明示「上次同步」；
     没有任何后台记录时整张卡不出现（不显示「未知」）。
   - 子代理/工作流摘要：若其他任务已传入 `LiveSubagentWorkflow`，以同样的末尾摘要行兼容保留。
4. 步骤下钻仍是 `ConversationTimeline` → `StepListSheet` → `StepDetailDialog`。

## 实现与边界

- 新增 `ConversationStatusLine` / `ConversationStatusSummary`（纯 Kotlin 投影 + Compose 行），只消费真实字段。
- `LiveSessionScreen`：删除 `viewMode`、`SegmentedTabs`、菜单切换项、`LiveWorkStatusBar` 与完整记录列表；
  `visibleCount`/`visibleTail`/滚动跟随改为单一列表。
- 不改 voice / repository / offline / ComposerPill，不改版本，不提交不发布。

## 验收

- 无活动/完整切换；对话只有一条时间线，步骤详情仍可下钻返回。
- 状态行去重（有 running 工具摘要时不重复）、后台运行/完成/失败/无数据/stale 各态与详情入口。
- 相关 Android 单测与 `assembleDebug`。