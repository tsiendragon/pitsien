# Workflow 展示 Stage 3 结果

## 改动

- 新增 `app/src/main/java/com/sam/pidash/ui/live/WorkStatusStrip.kt`：纯函数
  `workStatusStrip`、可测试模型 `WorkStatusStripModel`，以及单行 `WorkStatusStrip`。
  模型拆分 `focusText` / `restText` / `trailingText`，运行中焦点名称 SemiBold，其余文本次级色；
  待处理优先，非失败待处理使用错误色 `StatusDot`，失败待处理使用 `FailureGlyph`。
  无工作、stale、仅完成记录均不生成模型；聚合计数存在但明细缺失时使用安全的聚合文案。
  TalkBack 描述以 `查看子 Agent / 工作流` 开头，包含真实运行中/待处理计数与失败标签。
- 修改 `app/src/main/java/com/sam/pidash/ui/live/LiveSessionScreen.kt`：在投递方式之后、
  `ComposerPill` 之前按非空模型渲染状态条；点击清除单项选择并打开现有只读汇总 sheet。
  菜单入口、`onOpenAgent`、`onOpenCompletion` 未改。
- 新增 `app/src/test/java/com/sam/pidash/ui/live/WorkStatusStripTest.kt`：13 个用例，覆盖空/
  完成/stale、运行中进度和多项聚合、失败/非失败待处理、无明细防呆、点击和语义、48dp、
  三类 glyph、200% 字体下单行 trailing，以及 light/dark 截图。
- 新增截图基线：
  - `app/src/test/screenshots/work-status-strip.png`（运行中，light）
  - `app/src/test/screenshots/work-status-strip-pending.png`（失败待处理，light）
  - `app/src/test/screenshots/work-status-strip-dark.png`（失败待处理，dark）

未修改 `NativeTranscriptCards.kt`、Stage 2 卡片、既有 `conversation-*.png`，未提交 git，未改版本号。

## 验证

工作目录 `apps/dashboard/android`，环境：

```bash
export JAVA_HOME=/home/tsien/devtools/jdk-17 ANDROID_HOME=/home/tsien/Android/Sdk
```

执行结果：

1. `./gradlew :app:compileDebugKotlin --offline`：成功。
2. `./gradlew :app:testDebugUnitTest --offline --tests 'com.sam.pidash.ui.live.WorkStatusStripTest'`：
   13 tests，0 failures / errors / skipped。录制后再次普通运行也通过。
3. `./gradlew :app:testDebugUnitTest --offline --tests 'com.sam.pidash.ui.live.WorkStatusStripTest' -Proborazzi.test.record=true`：
   成功，仅生成上述 3 张新基线。
4. `./gradlew :app:verifyRoborazziDebug --offline --tests 'com.sam.pidash.ui.live.WorkStatusStripTest'`：
   成功。
5. 回归命令：

   ```bash
   ./gradlew :app:testDebugUnitTest --offline \
     --tests 'com.sam.pidash.ConversationTimelineTest' \
     --tests 'com.sam.pidash.ConversationTailTest' \
     --tests 'com.sam.pidash.DesignTokenGuardTest' \
     --tests 'com.sam.pidash.ui.live.WorkSummarySheetTest'
   ```

   共 84 tests，83 通过，1 失败；`ConversationTailTest` 23、`DesignTokenGuardTest` 6、
   `WorkSummarySheetTest` 7 全部通过。失败为
   `ConversationTimelineTest.replyProseSpansTheFullWidthAndMenuOverlaysWithoutHidingTheLastLine`，
   断言“菜单只叠入正文边缘”（`ConversationTimelineTest.kt:1350`）。该用例检查并行会话修改的
   回复消息布局，与 Stage 3 状态条无关；未修改其实现、断言或截图。

## 遗留

- 上述回复菜单布局回归仍失败，留给负责 `NativeTranscriptCards.kt` 的并行改动处理。
- 首次截图 verify 与回归并发运行时共享 `app/build/test-results` 导致 XML 写入冲突；分开串行重跑后
  verify 成功，不是代码或截图差异。
- 未执行全量测试或全量截图录制，避免覆盖并行会话的旧基线。
