# 正文两端对齐 + 底部只显示运行中工作

用户真机截图反馈两处：

1. 正文行右边缘参差不齐（连续中文段落每行末尾空出一块），希望像中文排版那样两端对齐。
2. 底部一直挂着「● T1 工具与文件图标待处理 >」，App 内没有任何处理入口（点击只打开只读的
   子 Agent / 工作流汇总 sheet），而且它是一个早已失败的历史子 Agent 任务。

## 根因

- `ui/markdown/MarkdownBody.kt` 的段落、列表项使用默认 `TextAlign.Start`；平台
  `TextAlign.Justify` 只有 `JUSTIFICATION_MODE_INTER_WORD`，连续中文没有词间空格可拉伸，
  实测非末行仍差 12px。
- `data/remote/LiveFeatures.kt` 的 `hasAttention` 把历史 `failed` 状态也计入 attention，
  `pendingCount` 还把 `workflowsFailed` 算作待处理；`ui/live/WorkStatusStrip.kt` 在仅有
  pending 或 pending+running 时都会显示「N 项待处理」，但 App 无处理入口。

## 修复

### 正文两端对齐（`MarkdownBody.kt`）
- 段落、列表项使用 `TextAlign.Justify`（段落 `fillMaxWidth`，列表文本 `weight(1f)`，引用递归）。
- `cjkJustifiedText`：先按自然布局测出每行剩余空隙，只对行内相邻普通字符间隙分配
  `SpanStyle(letterSpacing = …)`；跳过空白、零宽字符与 `fontFamily == PiType.codeFamily`
  的行内代码区间，不拉伸行尾字符；保留 1px 安全余量防止舍入多折行；候选行数不得增加；
  有界迭代 3 次，原字符串与 tap/annotation 索引不变。
- 标题、表格、代码块、公式、用户气泡保持原样；行内代码保持单行且无字距 span。
- 引用块竖线改为 `Box.drawBehind` 绘制，避免 `IntrinsicSize` 无法衡量同步测量容器。
- 含 inlineContent（公式/图片）的段落退回平台 `TextAlign.Justify` 路径。

### 底部状态条（`WorkStatusStrip.kt`、`LiveFeatures.kt`、`WorkSummarySheet.kt`、`ConversationTimeline.kt`）
- `hasAttention = needsAttention || stalled`；`pendingCount` / `hasAttention` 不再计入
  `workflowsFailed`，只算 `agentsAttention + workflowsPaused`。
- `workStatusStrip` 仅当 `summary.running > 0` 时返回；模型与 UI 只描述运行中工作
  （名称、进度、数量、PulsingDot、48dp、只读 sheet 入口），不再出现「待处理」或失败条目。
- 失败记录仍作为历史保留：时间线与汇总 sheet 用 `LIVE_WORK_FAILED_STATUSES` 显示失败图标与
  文案；汇总文案由「N 项待处理」改为「N 项需关注」。

## 验证

- 全量 `:app:testDebugUnitTest --rerun-tasks`：128 个测试类，1144 项，0 失败 0 错误 0 跳过。
- `MarkdownJustifyTest` 实测（672px 正文宽；引用 648px、列表 636px）：
  连续中文非末行差 ≤1.0px、带空格中文 0px、行内代码 0/1.0px 且 `adb reverse` 234px /
  `confirm` 162px 无字距 span、引用 1px、列表 1px、末行与单行保持自然。
- 受影响截图基线 21 张（正文 19、工作状态条 2）目检后重录，7 个截图测试类 103 项 verify 通过。
- `:app:assembleDebug --offline` 成功。
