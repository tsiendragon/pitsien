# 表格列宽可读性修复

真机截图：三列表格（block / 用途 / 对应现有数据）在 360dp 屏幕上「用途」列每行只放
2 个汉字，英文被拆成 `ma/rkdo/wn`，中英文都难以阅读。

## 根因

`ui/markdown/MarkdownBody.kt` 的 `TableBlock`：
- `measureColumns` 把每列自然单行宽度 clamp 到 `[ColumnMinWidth=56dp, ColumnMaxWidth=240dp]`。
- 表格超宽时 `shrinkToFit(natural, available)` 只收缩 `widths >= ColumnMaxWidth` 的列，
  且这些列的 slack 按 `ColumnMaxWidth - ColumnMinWidth` 计算。
- 截图表格中只有「用途」列达到 240dp 上限；「对应现有数据」列自然宽度约 220dp（未到上限）。
  于是「用途」列独自吸收全部超宽（约 184dp），从 240dp 被压到 56dp 下限；
  其他列不动。逐列看是"能放下三列"，但每列实际只剩 36dp 内容宽度。

## 修复

改写 `shrinkToFit`（保持函数名与纯函数属性，便于测试）：
- 新增可读保底宽度 `ColumnComfortMinWidth = 120.dp`（约 6–7 个汉字/行）。
- 每列的收缩地板 = `min(自然宽度, ColumnComfortMinWidth)`：
  - 自然宽度小于 120dp 的窄列（如「变更」64dp）没有收缩空间，保持测得宽度；
  - 宽列（包含未到 240dp 上限、但有富余的列）都以 120dp 为地板参与收缩。
- 所有有富余的列（`width > floor`）按各自 slack 等比例分摊 `excess`：
  `factor = (excess / totalSlack).coerceAtMost(1.0)`，每列 `width -= slack * factor`。
- 如果 `excess > totalSlack`（即使全部压到地板仍放不下），`factor = 1.0`，各列停在地板，
  表格保持超宽 → 走现有横向滚动 + 「表格共 N 列，可横向滑动」提示。
- `TableBlock` 中的 `overflowing -> shrinkToFit(natural, available)` 调用形式不变；
  `growToFill` 与 `measureColumns` 不变。
- 不改动 `TableBlock` 的整体结构、拖拽视口、对齐、`MarkdownVisualStyleTest` 约束的
  分隔线与 padding 文案（`CellPadV = 10.dp` 等）。

预期截图表格：自然宽度约 56/240/220，合计 516，excess≈180；两列宽列按比例收缩后约
56/140/136，全部在 336dp 正文列内、无需横滑，每列每行可放 6–7 个汉字。

## 测试

在 `app/src/test/java/com/sam/pidash/ui/markdown/MarkdownTableTest.kt` 新增：
1. `aSingleWideColumnIsNotCrushedToFitTheScreen`：构造截图同形表格（窄列 + 长中文列
   240dp + 中长列 < 240dp），渲染后断言：
   - 长中文列单元格宽度 >= 110dp（修复前约 56dp，会失败）；
   - 中长列也参与了收缩；
   - 表格总宽不超过视口时不出现在横滑提示，或者若仍超宽则提示出现（以实际实现为准，
     在实现后确认并断言具体期望：三列合计应能放进 336dp，无横滑提示）。
2. `overflowingTableKeepsAReadableFloorAndScrolls`：5 列长内容表格，断言：
   - 每列宽度 >= 120dp（地板）；
   - 网格比滚动容器宽，出现「表格共 5 列，可横向滑动」；
   - 仍可 swipeLeft 滚动。
3. 既有 `columnWidthsAreClampedToTheReadableRange`、`headerAndEveryRowShareOneColumnWidth`、
   `aNarrowTableFillsTheReadingColumnWithoutAScrollHint`、`aWideTableScrollsSidewaysAndSaysSo`、
   `noCellDrawsItsTextOutsideItsOwnBox` 必须保持通过（不得弱化断言）。
4. 可选纯函数测试：`shrinkToFit` 比例收缩的数值断言（如 56/240/220 → 合计 336，前三列
   都 >= floor 或保持 natural）。若 `shrinkToFit` 目前 private，可改为 internal。

## 验证

```bash
export JAVA_HOME="$HOME/devtools/jdk-17" ANDROID_HOME="$HOME/Android/Sdk"
./gradlew :app:compileDebugKotlin --offline
./gradlew :app:testDebugUnitTest --offline --tests 'com.sam.pidash.ui.markdown.MarkdownTableTest' \
  --tests 'com.sam.pidash.ui.markdown.MarkdownVisualStyleTest' \
  --tests 'com.sam.pidash.ui.markdown.MarkdownVisualStyleScreenshotTest' \
  --tests 'com.sam.pidash.ui.markdown.MarkdownIncrementalTest'
./gradlew :app:assembleDebug --offline
```
若 `markdown-table*.png` 基线因列宽变化发生变化，确认差异符合预期后只重录这几张
（`-Proborazzi.test.record=true` 对应测试，再 verify）。不要重录无关截图。

## 约束

- 只改 `MarkdownBody.kt`、`MarkdownTableTest.kt`（如需可加纯函数测试）以及受影响截图。
- 不碰其他工作区未跟踪文件；不提交 git、不改版本号。
