# 启动缓存优先最小闭环结果（REL594）

日期：2026-12-10。仅工作区改动，**未提交、未发布**；未改 voice、未改历史分页最新逻辑、未加时间字段。

## 已实现

- `LivePiRepository`：新增 `cacheLoading: StateFlow<Set<SessionKey>>`
  - `focus(key)` 进入 `loadCachedDetail` 前同步加入该 key（占位立即生效，不依赖磁盘 IO 时序）。
  - `loadCachedDetail` 的协程体全部退出路径（cacheKey 缺失、无快照、快照不匹配、焦点已变、异常）由 `try/finally` 统一移除 key。
  - `unfocus(key)`（最后一个 owner 时）与 `clearBackend(id)` 清理，切换会话不残留 pending。
  - 设计取舍：网络失败路径不改 `cacheLoading`（它在布局期就已清除），失败由现有 `errors[sessionKey]` 表达，避免扩大改动面。
- `LiveSessionScreen`：
  - 读取 `cacheLoading`；`visibleCount == 0` 且 `detail == null` 且该 key pending 时显示轻量「正在读取本机缓存…」骨架（无 spinner、无时间承诺），否则走原有空态（首次同步 spinner / 无消息）。
  - `detail != null` 时行为完全不变。
  - `cachedSnapshot != null && errors[sessionKey] != null` 时在缓存条上方显示「同步失败，显示本机缓存」。
- 新增 `ui/live/LiveSessionEmptyState.kt`：纯函数 `liveTranscriptEmptyState(hasDetail, cacheLoading, visibleRows)`、`liveCacheSyncFailureBanner(hasCachedSnapshot, error)` 与占位 Composable，便于无 Compose harness 测试。

## 测试

环境：`JAVA_HOME=$JAVA_HOME`，`ANDROID_HOME=$ANDROID_HOME`。

```
cd apps/dashboard/android
./gradlew --offline testDebugUnitTest \
  --tests "com.sam.pidash.data.repo.LiveStartupCacheTest" \
  --tests "com.sam.pidash.LiveSessionEmptyStateTest" \
  --tests "com.sam.pidash.data.repo.LivePiRepositoryOfflineTest"
./gradlew --offline assembleDebug
```

- `LiveStartupCacheTest`：4 tests / 0 failures
  - `focusShowsCachePendingAndAbsentSnapshotClearsItWithoutDetail`（用 gated cache 卡住 `load`，观察 pending 设置后无快照也能清除）
  - `diskSnapshotShowsWhileTheFirstServerSyncIsStillRunning`（本地快照先于慢网络显示，随后服务器版本替换并清除缓存标记）
  - `failedSyncKeepsTheCachedSnapshotAndRecordsItsError`（连接失败保留磁盘快照 + `errors` 标记）
  - `switchingSessionDoesNotLeaveTheOldKeyPending`（焦点切换/取消后 `cacheLoading` 为空）
- `LiveSessionEmptyStateTest`：5 tests / 0 failures（空态纯函数三态、有内容时不覆盖、失败横幅条件）
- `LivePiRepositoryOfflineTest`：5 tests / 0 failures
- `assembleDebug`：BUILD SUCCESSFUL，产物 `app/build/outputs/apk/debug/app-debug.apk`

## 未跑 / 已知失败（其他并行任务，未修）

全量 `:app:testDebugUnitTest` 未在此轮重跑。据 `REL594-STARTUP-CACHE-STATUS.md` 基线：
`ConversationTailTest.kt:410`、`:472`，`LiveSessionClientTest.kt:312` 失败，属并发 worktree 改动，本任务只记录。

## 待验

- 真机：冷启动进入会话时骨架是否真的先于网络出现、滚动/IME/旋转下无跳动；「同步失败，显示本机缓存」与缓存条是否重复观感偏重。
- 未做 Roborazzi 截图基线更新（本轮未涉及截图测试）。