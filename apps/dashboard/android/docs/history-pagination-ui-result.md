# Live 历史向前分页 UI 接线结果（部分完成）

worktree `/tmp/pidash-rel594`（HEAD `01c24e40`，未提交，未发布）。只动了历史 UI 接线与测试；
Goal / 子 Agent / 启动相关的最新改动保持原样，缓存默认值与数据层未改。

## 已完成（代码）

- 新文件 `app/src/main/java/com/sam/pidash/ui/live/ConversationHistory.kt`
  - `ConversationHistoryHeader`（纯数据）：`hasMore/loading/error/capped/dropped/offline`；
    `visible` 仅在真有话说时为真（无更多且无 note → 不占 item，也不显示「已加载全部」）；
    `canLoad` 排除 loading / capped / offline。
  - `conversationHistoryHeader(state, offline, retained)`：仓库 `LiveHistoryState` → 头部状态；
    offline（本机缓存）时不显示 spinner、不显示请求错误，只显示「联网后加载更早内容」；
    `retained`（`detail.entriesTruncated`）让缓存中未取全的历史仍承认还有更早内容。
  - `ConversationHistoryHeaderRow`：hasMore → 「加载更早消息」；loading → spinner 且整行不可点；
    error → 原文 + 「重试」（整行点击与重试按钮同一入口）；capped → 「已达到本机保留上限，更早的消息不会继续加载」；
    dropped → 「重新同步后，本机已加载的更早消息丢失，历史不连续」。
  - 前插定位：`ConversationScrollAnchor` / `captureConversationAnchor`（跳过 header 与 tail，取首个可见会话行 key + 绝对 index + offset）、
    `conversationItemKeys`、`restoredConversationIndex`（仅当该行真的后移才恢复）、`isHistoryPrepend`。
- `ConversationTimeline.kt`
  - 新参数 `history: ConversationHistoryHeader?`、`onLoadOlder: () -> Unit`；顶部 `item(key = ConversationHistoryKey)`。
  - 点击 header 时记录 anchor，`LaunchedEffect(rowKeys, showHistory, showTail)` 在节点后移后 `scrollToItem(index, -offset)`，
    不跳旧消息、不跳底部。
  - `conversationItemCount(rows, work, tail, history = null)` = history item + rows + 单个 tail item，
    work 已并入 tail 的结构保持兼容（默认参数，旧调用不变）。
- `LiveSessionScreen.kt`
  - `live.history.collectAsState()` 取本会话分页状态；`historyHeader = conversationHistoryHeader(state, offline = cachedSnapshot != null, retained = detail?.entriesTruncated == true)`。
  - `visibleCount = conversationItemCount(...)`（含 header），空状态/滚动跟随因此与列表一致；`onLoadOlder` 只在 `canLoad` 时调 `live.loadOlder`。
  - 滚动观察新增 `firstKey`：顶部是 history item 时 `isNearLatest` 不解除「不跟随」，前插不会被当成用户回到底部（`automaticScroll` 由 Timeline 内部恢复，不触发跟底）。

## 已完成（测试，编译通过）

`app/src/test/java/com/sam/pidash/ConversationTimelineTest.kt` 新增 6 个用例：
`historyHeaderAppearsOnlyWhenThereIsSomethingToSay`、`loadingHeaderShowsASpinnerAndIgnoresTaps`、
`failedPageShowsTheRealErrorAndOneRetry`、`staleCappedAndDroppedHistoryAreStatedNotHidden`、
`prependingAPageKeepsTheRowUnderTheThumb`（含 `restoredConversationIndex` 正反例）、
`tappingTheHeaderAsksForOnePageAndCountsIt`（计数含 header 与不含 header）。
fixture 已透传 `history` / `onLoadOlder`。

## 验证状态

- `./gradlew :app:compileDebugKotlin --offline`：BUILD SUCCESSFUL（本文件新增代码无编译错误；仅既有弃用警告）。
- `./gradlew :app:compileDebugUnitTestKotlin --offline`：BUILD SUCCESSFUL。
- `./gradlew :app:testDebugUnitTest --tests com.sam.pidash.ConversationTimelineTest`：**全类 35 个用例在
  `RenderNodeNatives.nCreate` 处 `UnsatisfiedLinkError` 失败**，与被测代码无关：Robolectric 原生图形库在本机
  （Robolectric NATIVE graphics + `roborazzi`）加载不到，纯 JVM 的 `groupConversation` 用例同样失败，
  说明是环境问题而非本次改动。**新增 UI 用例的断言尚未真正跑通。**
- `./gradlew :app:assembleDebug --offline`：已启动（task `bash-a2b4`），结果未取。

## 未完成 / 下一步

1. 取 `assembleDebug --offline` 结果（日志 `/tmp/pi-background/a9f41d9be36271c6-2851098/bash-a2b4.log`）。
2. 找到本机 Robolectric native 运行时可用的方式（例如 Robolectric 版本/SDK 组合、`-Drobolectric.graphicsMode=LEGACY`、
   或复用主仓已通过同类测试的 gradle 配置）后重跑 `ConversationTimelineTest`，修到新增 6 个用例真正通过；
   可先把纯逻辑断言（header 可见性、canLoad、restoredConversationIndex、itemCount）拆到不依赖 Compose 渲染的测试类。
3. 若数据层出现编译错误，按任务约定只记录、不修（当前无此类错误）。
4. 未改：缓存默认值、数据层（`LiveHistory.kt` / `LivePiRepository.loadOlder` 原样使用）、Goal/子 Agent/启动相关代码。