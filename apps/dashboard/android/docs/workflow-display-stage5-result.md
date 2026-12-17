# Workflow 展示修复（Stage 5）结果

## 改动

- `app/src/main/java/com/sam/pidash/ui/live/WorkflowCard.kt`：使用终态状态集合识别成功、取消/中断及失败状态；非失败终态收成摘要，取消/中断 glyph 使用静态中性 `StatusDot`，状态词保留 `liveWorkStatusLabel` 的真实值（“已取消”/“已中断”）。成功终态仍使用 `SuccessGlyph`。失败仍优先按失败态展示；运行阶段动画行为保持不变。
- `app/src/test/java/com/sam/pidash/ui/live/WorkflowCardTest.kt`：新增 cancelled/interrupted 回归用例，检查状态词、completion 摘要、meta，以及不显示阶段进度、呼吸点和阶段行。
- `app/src/main/java/com/sam/pidash/ui/live/WorkSummarySheet.kt`：删除无消费者的 `LiveWorkSummary.focus`；保留其余字段。全仓检索未发现该字段消费者。

## 验证

环境按要求设置 `JAVA_HOME=/home/tsien/devtools/jdk-17`、`ANDROID_HOME=/home/tsien/Android/Sdk`，Gradle 均使用 `--offline`。

- `:app:compileDebugKotlin`：成功。
- 指定单测（WorkflowCardTest、WorkStatusStripTest、WorkSummarySheetTest、DesignTokenGuardTest、ConversationTailTest）：构建成功；20 项中 18 通过、2 失败。失败仅为既有 `unanchoredCompletionStaysBetweenMessagesAndOpensItsRecord` 与 `unanchoredCompletionDarkScreenshot`（WorkflowCardTest.kt:431），与 Stage 4 记录的并行普通消息布局差异相同。新增终态回归通过。
- targeted verify `:app:verifyRoborazziDebug --tests 'com.sam.pidash.ui.live.WorkflowCardTest'`：同样被上述两项 completion-card 截图差异阻断；未重录任何基线。6 张 workflow PNG 未报告变化，2 张 completion PNG 属并行布局影响。

复现命令：

```bash
cd /home/tsien/repos/pitsien/apps/dashboard/android
export JAVA_HOME=/home/tsien/devtools/jdk-17 ANDROID_HOME=/home/tsien/Android/Sdk
./gradlew :app:compileDebugKotlin --offline
./gradlew :app:testDebugUnitTest --offline --tests 'com.sam.pidash.ui.live.WorkflowCardTest' --tests 'com.sam.pidash.ui.live.WorkStatusStripTest' --tests 'com.sam.pidash.ui.live.WorkSummarySheetTest' --tests 'com.sam.pidash.DesignTokenGuardTest' --tests 'com.sam.pidash.ConversationTailTest'
./gradlew :app:verifyRoborazziDebug --offline --tests 'com.sam.pidash.ui.live.WorkflowCardTest'
```

## 遗留

并行 `NativeTranscriptCards.kt` 布局对应的两张 `conversation-completion-card*.png` 仍有差异；按要求未重录。其它并行改动未触碰。
