# 表格列宽测量按渲染后的行内内容计算

真机/模拟器复测：360dp、字体缩放 100% 下打开「个人agent」会话完整回复弹层，表格
`| block | 用途 | 对应现有数据 |` 第一列的行内代码 token 仍被折行（`confirm` 显示成
`confir` / `m`）。

## 根因

`ui/markdown/MarkdownBody.kt` 的表格列宽测量（`measureColumns`、`measureColumnFloors`）
直接测量单元格的原始 Markdown 文本（含 `` ` `` 反引号）并使用正文 `cellStyle`：
- 行内代码实际由 `InlineText` 渲染为等宽字体 `PiType.codeFamily`，前后各加一个空格且
  不显示反引号；
- 原始文本按比例字体测量，宽度与渲染结果不一致，token 地板（`UnbreakableAsciiToken`
  把 `` `confirm` `` 连同反引号当作一个 token，用正文字体测）算出的下限偏小；
- 于是该列按 CSS 最宽 token 求出的宽度小于实际渲染的等宽 token 宽度，被折行。

## 修复

1. 表格测量改为按「渲染后的行内内容」计算宽度：
   - 用 `MarkdownParser.inline(text)` 解析单元格行内 Markdown；
   - 按 `InlineText` 的渲染规则生成用于测量的形式：`MdInline.Text` 用原文字，`MdInline.Code`
     用等宽字体 `PiType.codeFamily`（+ 前后各一个空格），`Strong` 加粗、`Em`/`Strike` 沿用，
     `Link` 递归其子节点；反引号等 Markdown 标记不进入测量文本；
   - 混合样式宽度可用 Compose `TextMeasurer.measure(AnnotatedString, style, softWrap = false,
     maxLines = 1)` 一次得到（在 `TableMeasurements` 的 `TextMeasurer` 构造器中实现），
     保证自然列宽与真实渲染一致；
   - token 地板同理：从解析后的行内节点中取最宽不可断 ASCII token，用其实际样式
     （行内代码用等宽字体加前后空格；正文用 `cellStyle`）测量。
2. 保持 `TableMeasurements` 可缓存、增量（`MarkdownIncrementalTest` 的调用计数语义不变或
   同步更新为同样合理的增量断言）；需保留测试可注入的测量接口，可用独立函数接口支持
   解析后测量，测试构造器继续兼容或同步调整。
3. 保持上一轮规则不变：`ColumnComfortMinWidth = 120dp`、不可断 token 地板、按 slack
   等比收缩、到地板后横向滚动并提示、大字体下仍保持文件名/标识符整行。
4. 不改变 `InlineText` 渲染本身（本次只改表格测量，不改正文/行内代码显示样式）。

## 测试

`app/src/test/java/com/sam/pidash/ui/markdown/MarkdownTableTest.kt` 新增：
1. 构造含行内代码第一列的表格（同「个人agent」：`| block | 用途 | 对应现有数据 |`，行包括
   `` `confirm` `` 等）：360dp 下渲染后断言所有行内代码文本 `textLayoutResult().lineCount == 1`
   且完整在单元格内，列宽适配正文宽度（或按规则横滑，以实际期望为准并在结果说明）。
2. 行内代码列宽 >= 该 token 的等宽渲染宽度 + 左右 padding。
3. 既有测试（`headers…`、`columnWidthsAreClamped…`、`aSingleWideColumn…`、文件名、
   `overflowingTable…`、`MarkdownIncrementalTest` 调用计数等）全部保持通过；若主要期望值
   因测量改为解析后文本而变化，核对语义后做最小必要调整并在结果中说明。
4. 截图基线如 `markdown-table*.png` 因折行减少而变化，确认差异符合预期后只重录这几张。

## 验证

```bash
export JAVA_HOME="$HOME/devtools/jdk-17" ANDROID_HOME="$HOME/Android/Sdk"
./gradlew :app:compileDebugKotlin --offline
./gradlew :app:testDebugUnitTest --offline --tests 'com.sam.pidash.ui.markdown.*' \
  --tests 'com.sam.pidash.ConversationTimelineTest' --tests 'com.sam.pidash.MarkdownImageTest'
./gradlew :app:assembleDebug --offline
```
（record 用 `-Proborazzi.test.record=true`，随后不带 record verify。）
