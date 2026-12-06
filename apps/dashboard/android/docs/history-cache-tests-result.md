# 历史缓存上限与数据层测试结果（未完成）

状态：**代码与测试已写好，测试因并行改动未跑通**。未提交。

## 已完成的改动

默认上限统一为 64 会话 / 全局 128 MiB / 每会话 16 MiB，单一来源：

- `app/src/main/java/com/sam/pidash/data/local/LiveDetailCache.kt`
  `LiveDetailCacheLimits` 新增 `companion object`：`DEFAULT_MAX_ENTRIES=64`、
  `DEFAULT_MAX_TOTAL_BYTES=128L*1024*1024`、`DEFAULT_MAX_ENTRY_BYTES=16*1024*1024`，构造默认值引用它们。
- `app/src/main/java/com/sam/pidash/data/local/SettingsPrefs.kt`
  `DEFAULT_CACHE_MAX_SESSIONS/TOTAL_MB/SESSION_MB` 改为从上面常量推导（64/128/16）。
  读取仍是 `prefs.getInt(key, DEFAULT)` —— **已持久化的用户值照旧优先**，clamp 范围（16..4096 / 32..8192 / 4..1024）与 setter、`computeCacheLimits()`、`cacheLimits` flow、清理路径均未改。
- `app/src/main/java/com/sam/pidash/ui/backends/SettingsCards.kt`
  仅「最多缓存会话数」档位补上 64（原为 128..2048，默认 64 会没有选中项），其余档位与文案不变。

## 新增/修改的测试

新增 `app/src/test/java/com/sam/pidash/data/repo/LiveHistoryTest.kt`（纯函数，无 Android/网络）：
entry identity（含无 id 行不去重）、`historyCursor`、`nextHistoryCursor`、
`prependOlder`（前插、边界去重、页内重复、整页重复返回同一实例、stream/tool id）、
`composeTranscript`、`rebaseHistory`（连续/仅重复最新行/不连续返回 null/空侧）、
`MAX_TRANSCRIPT_ENTRIES=4000` 上限裁剪与 `LiveHistoryState.canLoad`。

新增 `app/src/test/java/com/sam/pidash/data/repo/LiveHistoryPagingTest.kt`（复用
`data/remote/LoopbackHttpServer.kt` fixture，`LivePiRepository` 直接构造）：
双击单飞（第二个 `loadOlder` 不产生第二次请求、不打断在途页）、失败后重试、
请求在途时收到 live delta 且前插后仍在、sessionId 变更后旧响应被丢弃、
切换会话后旧响应不落到别处、接受页后加密缓存写入（`unfocus` 触发 flush 后断言 `save` 内容）。

修改既有测试对旧默认值的硬编码：
- `data/local/SettingsPrefsTest.kt`：默认值断言改 64/128/16 并断言等于 `LiveDetailCacheLimits()`；新增 `aStoredValueBeatsTheNewDefault`（预置 512/512/64 旧值仍生效）。
- `data/local/LiveDetailCacheTest.kt`：新增 `defaultLimitsAreSixtyFourSessionsAnd128MiBTotal16MiBEach`、`theDefaultPerSessionBudgetKeepsAnOrdinaryTranscriptWhole`；字节上限用例改用 `DEFAULT_MAX_TOTAL_BYTES`。
- `data/local/CacheLimitsConfigTest.kt`：1536 KiB / 64 MiB 字面量改用新常量。

## 运行结果

命令（`<worktree>/apps/dashboard/android`）：
```
JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME \
  ./gradlew :app:testDebugUnitTest --offline \
  --tests com.sam.pidash.data.repo.LiveHistoryTest \
  --tests com.sam.pidash.data.repo.LiveHistoryPagingTest \
  --tests com.sam.pidash.data.local.LiveDetailCacheTest \
  --tests com.sam.pidash.data.local.CacheLimitsConfigTest \
  --tests com.sam.pidash.data.local.SettingsPrefsTest
```

1. 基线 `:app:compileDebugUnitTestKotlin`：BUILD SUCCESSFUL 1m30s（改动前）。
2. 第 1 次：FAILED —— 我的 `List<JsonElement>.ids()` 接收者不匹配（9 处），已修。
3. 第 2 次：FAILED —— 同上，取的是 `LiveDetail` 而非 `entries`，已改为 `entries.ids()`。
4. 第 3 次（当前）：**FAILED**，失败点在别人的并行改动：
   `ConversationTimelineTest.kt:148:4` 与 `173:24` `Unresolved reference 'ConversationHistoryHeader'`，
   `154:34` 类型推断失败。同一时间窗内 `ui/live/ConversationTimeline.kt`(00:38) 与
   `ConversationTimelineTest.kt`(00:40) 被另一进程改写，`ConversationHistory.kt` 正在新增。
   源集编译失败 → 单测任务整体没跑，**我的测试一条都没执行**。

## 未验证 / 剩余

- 5 个测试类的实际通过数、失败断言：未获得（阻塞于上面的并行编辑）。
- 未跑全量 `:app:testDebugUnitTest`，未跑 `assembleDebug`，未提交。
- 若 `SettingsCardsTest`、`PageStyleScreenshotTest` 快照里出现 64 档位差异，需要看渲染结果决定是否重生成截图。

## 下一步（新会话第一件事）

等 `ui/live/ConversationHistory.kt` + `ConversationTimeline.kt` + `ConversationTimelineTest.kt` 的那轮编辑落定（源集能编译），重新执行上面那条命令；对
`LiveHistoryTest` / `LiveHistoryPagingTest` 的失败逐条修断言，然后把精确的 tests/failures 计数与耗时补进本文件。