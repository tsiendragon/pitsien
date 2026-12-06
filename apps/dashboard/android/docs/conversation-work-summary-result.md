# 子代理/completion 状态功能 — 本轮收尾结果（未提交）

## 已完成（代码）

1. `app/src/main/java/com/sam/pidash/data/remote/LiveFeatures.kt`
   - `completionPayload()`：优先读 `entry["data"]` 下的 `customType`/`details`/`content`（live 投影真实形状），
     兼容旧顶层 `customType/details`；其它 `customType` 不产生 completion。
   - `workCompletions()`：`output = completionBodyText(payload["content"])`（字符串或 content parts），
     `content` 不存在/空白时退回 `details.output|result|error`，都没有则 `null`（不编正文）。
     `display:false` 不作为读取条件，也不改 projector / workbench 扩展。
   - `fallbackSubagentWorkflow()`：`subagent_results` 的 `completed`/`pending` 明细里，status 属于
     settled（completed/succeeded/success/done/finished/skipped/failed/failure/error/cancelled/canceled/interrupted）
     的真实记录生成无正文 completion（workId/kind/status 均取原值）；同一 job 后来变回 running 则丢弃旧 completion；
     转写里的真实 completion 记录合并覆盖同 workId，最终按 `LIVE_COMPLETION_LIMIT` 截断。
2. `app/src/main/java/com/sam/pidash/ui/live/WorkSummarySheet.kt`（未跟踪文件，本次修改）
   - 去掉 `work.completions.filterNot { it.workId in listed }`，sheet 现在列出全部 completions；
     计数去重仍只在 `liveWorkSummary()` 里（`unlistedCompletions` + settled 记录计数）。
3. 新增测试（均已通过一次完整运行）：
   - `app/src/test/java/com/sam/pidash/data/remote/LiveFeaturesCompletionTest.kt`（13 例：嵌套 data/content、
     旧顶层兼容、缺正文/null、非 completion customType、每 job 最新记录+截断、settled fallback 无正文、
     重新 running 丢旧 completion、快照路径只认真实 completion、stale、显式 clear 不复活、activity 与 completion 解耦）
   - `app/src/test/java/com/sam/pidash/ui/live/WorkSummarySheetTest.kt`（6 例：listed 也显示 completion 且计数去重、
     缺正文提示 `接口未提供输出正文`、stale 只读提示+记录仍可见+无命令面、200% 字体下关闭目标 ≥48dp、
     关闭只回调 dismiss、截图）

## 已验证命令（通过）

```
export JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME
cd apps/dashboard/android
./gradlew :app:testDebugUnitTest --offline \
  --tests "*WorkSummary*" --tests "*LiveFeatures*" --tests "*ConversationTimeline*" \
  -Proborazzi.test.record=true
```
结果：`tests 53 failures 0 skipped 0`，BUILD SUCCESSFUL。
截图：`app/src/test/screenshots/work-summary-sheet.png`、`work-summary-sheet-large-font.png`（已生成，
都通过 8KB/可解码/视口尺寸/非空白断言；`work-summary-sheet.png` 已人工确认为真实 sheet 内容）。

## 未验证 / 遗留

1. **`assembleDebug --offline` 未运行**（预算用尽）。需紧接着执行：
   `./gradlew :app:assembleDebug --offline`。
2. **200% 字体截图与 1x 截图逐字节相同**：ModalBottomSheet 在独立窗口，`CompositionLocalProvider(LocalDensity ...)`
   不会影响它（探针已证实：outer fontScale 1.0→2.0 而截图相同）。`assertHeightIsAtLeast(48.dp)` 断言仍然有效
   （最小高度用 dp），但"大字体布局"这一项视觉证据尚未真正成立。下一步要么改用 Robolectric 系统字体缩放
   （`@Config(qualifiers=...)` 的 `fontScale` 在 ModalBottomSheet 新窗口是否生效未验证，探针写法中途编译失败被删），
   要么在测试注释里明确说明该限制、截图只做基准记录。
3. 无 `display:false` 进 entries 的代码改动（按要求不动扩展/协议）；即 live 会话中 completion 正文一般不会出现，
   sheet 会显示 `接口未提供输出正文` 或只显示 fallback 的真实 status——这是已核实的诚实口径，不阻塞。
4. 未提交、未改版本号、未跑全仓 npm test。

## 本轮额外发现（未处理，供后续判断）

`ConversationTailTest.kt:258` 报 `Member 'public' exposes its 'private-in-class' receiver type 'Harness'`
编译错误，属其它在途改动（git status 中大量其他已修改文件）；本次指定测试运行时该文件不参与编译所以未受影响。