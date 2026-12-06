# Live 历史分页与本地缓存 · 实际验证结论

worktree `<worktree>`（HEAD `01c24e40`，未提交、未发布）。基线计划见
`docs/history-pagination-cache-plan.md`。

## 结论（诚实版）

**部分完成。** 数据层可用且已编译通过；UI、缓存默认值与测试**尚未完成**。
本文件记录的是实际跑过的命令行与其输出，未跑的部分明确标注为未验证。

| 项 | 状态 |
| --- | --- |
| `./gradlew :app:compileDebugKotlin --offline` | **通过**（BUILD SUCCESSFUL，2m19s，仅既有 `Icons.Filled.KeyboardArrowRight` 弃用警告） |
| 数据层（DTO / client / repo / 合并） | 完成 |
| 顶部 history header UI | **未做** |
| 缓存默认 64 / 128 MiB / 16 MiB | **未做**（仍为 512 / 512 MiB / 64 MiB） |
| 新增测试（LiveHistoryTest 等 5 类） | **未做** |
| `assembleDebug --offline` | 未跑 |

## 本轮实际修掉的编译错误

1. `data/repo/LiveHistory.kt` 缺 `import kotlinx.serialization.json.JsonElement`，
   导致 `liveEntryIdentity` / `prependOlder` / `rebaseHistory` 全线 “未解析” 连锁错误。
2. `data/repo/LivePiRepository.kt` `loadOlder(key)` 首行与 `val mutex` 挤在同一行
   （`suspend fun loadOlder(key: SessionKey): Result<Unit> {        val mutex = …`）。
3. `data/repo/LivePiRepository.kt` `loadOlderPage` 的 `?: run { … return … }` 让编译器
   认为函数在 `cursor == null` 分支之后可能无返回值（`Missing return statement`），
   改为显式 `if (cursor == null) { …; return Result.success(Unit) }`。

修复后 `compileDebugKotlin` 干净通过（BUILD SUCCESSFUL in 2m 19s，
`15 actionable tasks: 1 executed, 14 up-to-date`）。随后复跑一次为
`compileDebugKotlin UP-TO-DATE` / `BUILD SUCCESSFUL in 18s`，确认当前工作树可用。
注意：本轮的第一次后台编译（59s）记录的是**修复前**的失败，不是当前状态。

## 已完成的数据层（已在编译中验证类型正确，行为未测）

- `domain/model/LiveModels.kt`：`LiveDetail.totalEntries` / `entriesTruncated`；
  `LiveEntryPage(entries, hasMore, nextBefore)`；`MAX_TRANSCRIPT_ENTRIES = 4000`。
- `data/remote/LiveSessionClient.kt`：`LIVE_HISTORY_PAGE_SIZE = 200`，
  `entries(id, before, limit)` 走 `/entries?limit=&before=`，本地拒绝 `limit > 200`
  与负数 `before`（服务端同规则，`registry.getEntries` 以 `before` 为排他下标）。
- `data/repo/LiveHistory.kt`：`liveEntryIdentity`（只认服务端 id：entry/message/
  toolCall/feature/sequence，无 id 不去重）、`historyCursor`、`nextHistoryCursor`、
  `composeTranscript`、`prependOlder`、`rebaseHistory`（无法锚定则返回 null → 丢弃旧行
  并在 `LiveHistoryState.dropped` 里记账）、`LiveHistoryState`。
- `data/repo/LivePiRepository.kt`：`history: StateFlow<Map<SessionKey, LiveHistoryState>>`、
  `loadOlder(key)`（每 session `Mutex.tryLock` 防双击、`isCurrentClient` /
  `sessionId` / `replayEpoch` 三重校验、去重前插、`MAX_TRANSCRIPT_ENTRIES` 裁剪标记
  `capped`）、`acceptLiveEvent`（delta 折进已加载 transcript，不清空旧页）、
  `publishWithHistory`（新快照用 `rebaseHistory` 对齐，保留已加载页）、
  `loadOlderPage` 对缓存态会话直接拒绝（`当前是本机缓存，刷新后才能加载更早消息`）。

## 未完成（下一轮必须做）

1. **UI 接线**（`ui/live/ConversationTimeline.kt`、`ui/live/LiveSessionScreen.kt`）：
   - 顶部 `item(key = ConversationHistoryKey)`，独立于 tail item；
   - `hasMore` → 「加载更早消息」可点；`loading` → 进度；`error` → 文案 + 重试；
     `!hasMore` → 不显示；
   - 离线/缓存态显示「离线可查看已缓存历史，联网后加载更早内容」，不得显示假同步；
   - `conversationItemCount(rows, work, tail)` 增加 history header 参数（默认 false，
     保持既有 `ConversationTailTest` 的 3 参数调用可编译），`visibleCount` / 空状态 /
     `LiveScrollPolicy` 跟随；
   - 前插时用 `LazyListState` 记录「前插前第一条可见 key + offset」，插入后用
     `scrollToItem(indexOf(key), offset)` 还原，且不得触发 `onAutoScroll()`。
2. **缓存默认值**：`SettingsPrefs` 从 512 / 512 MiB / 64 MiB 改到 64 / 128 MiB / 16 MiB。
   注意 `SettingsPrefsTest` 现有 4 个用例硬编码旧默认值（第 70–78 行），需同步改，
   并保留用户已存值（`prefs.getInt(key, 新默认值)` 即可，不迁移、不清空）。
   `ui/backends/SettingsCards.kt` 的选项档位（会话数 128…2048、总容量 64…2048 MB、
   单会话 16…256 MB）最小值不含 64 / 16，需小范围加入 64 会话档与 128 MB 总容量档，
   并保证 `selected` 落在选项内（否则 `SegmentedTabs` 无高亮）。
   `LiveDetailCacheLimits` 的硬编码默认（32 / 8 MiB / 1536 KiB）只在未注入
   `limitsProvider` 时使用，是否同步到 64 / 128 MiB / 16 MiB 需一并决定。
3. **测试**：`LiveHistoryTest`（identity 去重 / cursor / prepend / rebase）、
   repository 分页测试（0/1/多页、双击、失败重试、空页、epoch 变化丢弃）、
   `LiveSessionClient` entries 参数测试、缓存上限与离线恢复测试、
   `ConversationTimeline` 前插滚动位置测试。
4. `./gradlew :app:testDebugUnitTest --offline` 相关用例 + `assembleDebug --offline`。

## 可复现命令

```bash
cd <worktree>/apps/dashboard/android
JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME \
  ./gradlew :app:compileDebugKotlin --offline      # 已通过
JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME \
  ./gradlew :app:testDebugUnitTest --offline        # 未跑
```

## 并行任务影响

本 worktree 同时承载「子 Agent / Goal / 启动」改动（`GoalSummary.kt`、
`GoalStatusChip.kt`、`WorkSummarySheet.kt`、`StepListSheet.kt` 等）。本轮只改
`LiveHistory.kt`（加 import）、`LivePiRepository.kt`（`loadOlder` 与 `cursor` 分支），
未回滚任何他人改动。若后续 UI 接线与 tail 结构冲突，以保留最新 tail 结构为准。