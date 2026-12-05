# ConversationTailTest — 完成情况（未跑完的多测试验证）

## 已完成

- 新增 `app/src/test/java/com/sam/pidash/ConversationTailTest.kt`（15 个测试，全部通过）。
  - 纯投影：`backgroundSummary(null/空 snapshot)` 均为 null（无「未知」占位）；
    running/starting 合并计数；succeeded/failed/cancelled/timed_out/OTHER 各自文案；
    focus 优先级（失败 > 超时 > 运行中 > 最后一条）与 detail 只取真实字段（title/taskId、exit、error）。
  - `conversationStatusLine` 去重：runningStepRows >= 1 → null；空白/空白串 → null；trim 保留原文。
  - `ConversationTail.rowCount` / `isEmpty`：仅 statusLine/background/proofJobs 计数，
    `backgroundStale` 单独存在不算一行。
  - Compose/Robolectric（`@Config(sdk=[34], qualifiers="w360dp-h800dp-xhdpi")`，同 ConversationTimelineTest）：
    状态行只画一次、后台卡存在/不存在/运行中动作文案/stale「上次同步 · 只读」+ 无障碍描述、
    点后台卡与证明任务各触发一次回调（≥48dp）、子代理只有 WorkSummaryRow 一个门且 tail 不重复、
    `totalItemsCount == conversationItemCount(rows, work, tail)` 随 tail 增减保持一致。
- 删除了另一个包（`ui.live`）下重复的 `ConversationTailTest.kt` 草稿，入口只保留一个。
- 一致性检查：`LiveSessionScreen.visibleCount = conversationItemCount(conversationRows, visibleWork, conversationTail)`
  与 `ConversationTimeline` 的列表体（`WorkSummaryKey` 一项 + rows + `ConversationTailKey` 一项）一致，
  **无需修改**，未改任何生产代码。

## 可复现

```
cd $HOME/repos/pitsien/apps/dashboard/android
export JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME
export PATH=$JAVA_HOME/bin:$PATH
./gradlew --offline :app:testDebugUnitTest --tests "com.sam.pidash.ConversationTailTest"
```
结果：BUILD SUCCESSFUL；`app/build/test-results/testDebugUnitTest/TEST-com.sam.pidash.ConversationTailTest.xml`
tests=15 failures=0 errors=0。

## 未验证 / 下一步

1. 尚未运行 `ConversationTimelineTest`、`SessionChromeTest`、`DesignTokenGuardTest`（同一次命令即可）：
   `./gradlew --offline :app:testDebugUnitTest --tests "com.sam.pidash.ConversationTimelineTest" --tests "com.sam.pidash.SessionChromeTest" --tests "com.sam.pidash.DesignTokenGuardTest"`
2. `assembleDebug` 由主会话统一构建。
3. 期间工作区被并行任务持续修改（如 `ui/live/FontScaleProbe.kt` 曾短暂导致 `compileDebugUnitTestKotlin`
   报 "Source file not found"，随后自行恢复）；若再出现同类编译错误，先确认并行任务的临时文件已落盘。