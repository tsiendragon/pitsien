# Stage 2 执行结果（当前工作树）

## 已完成

- `groupConversation` 新增 completion 投影分组：真实 workflow launch / agent 行精确吸收；未锚定同 workId 仅保留 transcript 最后一条；稳定 key 基于 item.id；label 使用 workflow/agent 精确 ID 匹配，失败回退 workId。
- 删除尾部 WorkSummaryRow、相关 tag 和 work 投影；ConversationTimeline / conversationItemCount 移除 work 参数；tail 仅 statusLine/background/proofJobs。
- 原位 workflow 卡：发丝边框、失败底色、glyph/状态词、分段进度、最多四阶段与真实剩余数、真实失败错误、吸收结果摘要、stale 只读且无动画、详情 sheet 与 TalkBack。
- 内联 completion 卡：真实位置、正文/缺失提示、类型/meta、失败 glyph/状态、点击 workId；Agent 吸收结果与失败状态。
- Screen 点击 completion 打开聚焦只读 sheet，并按精确 workflow ID/workId/launch.workId 保留对应 workflow。
- 未实现 Stage 3 WorkStatusStrip，未改 Stage 1 投影、计划/mock、版本号，未提交。

## 本任务改动源码

- `/home/tsien/repos/pitsien/apps/dashboard/android/app/src/main/java/com/sam/pidash/ui/live/ConversationTimeline.kt`
- `/home/tsien/repos/pitsien/apps/dashboard/android/app/src/main/java/com/sam/pidash/ui/live/ConversationStatus.kt`
- `/home/tsien/repos/pitsien/apps/dashboard/android/app/src/main/java/com/sam/pidash/ui/live/LiveSessionScreen.kt`
- `/home/tsien/repos/pitsien/apps/dashboard/android/app/src/main/java/com/sam/pidash/ui/live/WorkSummarySheet.kt`
- `/home/tsien/repos/pitsien/apps/dashboard/android/app/src/main/java/com/sam/pidash/ui/live/WorkflowCard.kt`（新增）
- `/home/tsien/repos/pitsien/apps/dashboard/android/app/src/main/java/com/sam/pidash/ui/live/WorkCompletionCard.kt`（新增）

## 本任务测试

- `/home/tsien/repos/pitsien/apps/dashboard/android/app/src/test/java/com/sam/pidash/ConversationTimelineTest.kt`
- `/home/tsien/repos/pitsien/apps/dashboard/android/app/src/test/java/com/sam/pidash/ConversationTailTest.kt`
- `/home/tsien/repos/pitsien/apps/dashboard/android/app/src/test/java/com/sam/pidash/ui/live/WorkflowCardTest.kt`（新增）

## 新增截图（均已人工查看，record + targeted verify 通过）

目录：`/home/tsien/repos/pitsien/apps/dashboard/android/app/src/test/screenshots/`

- `conversation-workflow-running.png`
- `conversation-workflow-running-dark.png`
- `conversation-workflow-completed.png`
- `conversation-workflow-completed-dark.png`
- `conversation-workflow-failed.png`
- `conversation-workflow-failed-dark.png`
- `conversation-completion-card.png`
- `conversation-completion-card-dark.png`

未重录既有 `conversation-*` 基线。

## 已运行命令与结果

环境均为 `JAVA_HOME=/home/tsien/devtools/jdk-17 ANDROID_HOME=/home/tsien/Android/Sdk`，Gradle 均 `--offline`。

- `./gradlew :app:compileDebugKotlin --offline`：成功。
- `./gradlew :app:compileDebugUnitTestKotlin --offline`：成功。
- 受影响测试（ConversationTimelineTest、ConversationTailTest、ConversationVisualStyleTest、WorkSummarySheetTest、DesignTokenGuardTest、WorkflowCardTest）：最新一次共 105 个，104 通过，1 失败。
  - 失败：`ConversationTimelineTest.replyProseSpansTheFullWidthAndMenuOverlaysWithoutHidingTheLastLine`，`ConversationTimelineTest.kt:236` IllegalStateException。
  - 该用例属于并行修改的 NativeTranscriptCards 消息布局，不是 Stage 2 卡片；本任务未修改该布局源码。
- `./gradlew :app:recordRoborazziDebug --offline -Proborazzi.test.record=true --tests 'com.sam.pidash.ui.live.WorkflowCardTest'`：成功。
- `./gradlew :app:verifyRoborazziDebug --offline --tests 'com.sam.pidash.ui.live.WorkflowCardTest'`：成功，8 张新增基线通过。
- 全量 `./gradlew :app:verifyRoborazziDebug --offline`：1083 个测试，39 失败；其中 38 个为当前工作树其它并行改动导致的非 Stage 2 截图差异，另 1 个为上述消息布局测试。未覆盖这些非本任务基线。

## 未验证 / 剩余

- 需要在并行改动稳定后重跑上述 6 个受影响测试类，解决或确认消息布局用例的当前失败。
- 全量 `:app:testDebugUnitTest --offline` 和全量 Roborazzi verify 尚未在当前混合工作树中全绿。
- Stage 3 WorkStatusStrip、Stage 4 独立复核不属于本次完成范围。

## 新鲜执行的唯一推荐下一步

先确认并行的 `NativeTranscriptCards.kt` / `ConversationTimelineTest.kt` 修改已稳定，然后重跑六个受影响测试类；通过后再跑全量单测和全量 Roborazzi verify，不要批量重录非 Stage 2 基线。
