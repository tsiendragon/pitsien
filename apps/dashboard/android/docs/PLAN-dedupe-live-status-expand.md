# 修复重复状态行与重复展开全文入口

用户反馈真机截图出现两个「正在回复…」和两个「展开全文」入口。

## 现状根因

1. `LiveSessionScreen.kt`：`bottomBar` 的 `liveLine = operationText ?: when { busy -> "处理中…"; sessionRunning -> "运行中…"; owned -> "本机接管中"; ... }`
   与 `ConversationTimeline` 尾部 `tail.statusLine = conversationStatusLine(operationText, runningStepRows)`
   同源，无 running 工具行时两处都显示「正在回复…」/「正在思考…」/「正在执行命令：…」。
2. `NativeTranscriptCards.kt`（compact 助手分支 463-470 行）：
   预览因省略整块（表格/代码/图片）时 `omission != null` 渲染 `OmittedBlockNotice("代码较长，展开全文查看")`，
   随后 `if (long && !expanded)` 又渲染 `MessageExpandAction("展开全文（N 行）")`，二者打开同一个全文 sheet。
   非 compact 分支（531-533 行）同样可能同时出现 `OmittedBlockNotice` 与 `MetaAction("展开全部（N 行）")`。

## 修复

- 运行状态单一来源：对话尾部 `ConversationStatusLine` 保留（统一视图设计）；
  `LiveSessionScreen.bottomBar` 的 `liveLine` 不再使用 `operationText`。
  仅保留局部/连接状态：
  - `busy -> "处理中…"`（保留左侧呼吸点）
  - `owned -> "本机接管中"`
  - `sessionRunning && operationText == null -> "运行中…"`（没有可显示操作文案时的兜底，避免与尾部重复）
  - `heldElsewhere` 的「其他端控制中」独立显示不受影响
  - 呼吸点只在 `busy || sessionRunning` 时显示（与现在一致逻辑，但无 operationText 重复行）
- 展开全文单一入口：
  - compact 助手分支：`omission != null` 时只渲染 `OmittedBlockNotice`（它自己就是 48dp 展开全文入口，并说明省略了什么）；
    否则 `long && !expanded` 时渲染 `MessageExpandAction`。
  - 非 compact 分支：`omission != null` 时不再同时显示 `MetaAction(展开全部)`；否则 `long` 时显示 `MetaAction`。
  - `aShortReplyHasNoExpandDoor`、`longReplyOpensItsFullTextInsteadOfGrowingInPlace` 等既有约束保持。

## 验收

- 新测试：
  - `LiveSessionScreen` 层（或将 bottomBar 文案提取为可测纯函数）验证存在 `operationText` 时 bottomBar 不再显示其文案；
    busy/owned/heldElsewhere 仍显示各自文案。
  - `ConversationTimelineTest` 新增：含省略代码块的 long 回复只出现一个展开入口（`OmittedBlockNotice`），
    普通长文本回复仍显示「展开全文（N 行）」；`onAllNodesWithText("展开全文", substring=true)` 计数为 1。
- 既有受影响测试与截图基线按实际变化更新；只重录受本次修复影响的基线。
- `./gradlew :app:compileDebugKotlin --offline` 与相关测试通过；`:app:assembleDebug --offline` 成功。
