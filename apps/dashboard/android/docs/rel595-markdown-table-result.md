# REL595 Markdown 表格文字裁切修复（进行中，未提交）

Worktree：`apps/dashboard/android`
环境：`JAVA_HOME=$JAVA_HOME`、`ANDROID_HOME=$ANDROID_HOME`、不设 `GRADLE_USER_HOME`、全部 `--offline`；每次测试前 `rm -rf app/build/test-results/testDebugUnitTest` 且加 `--rerun-tasks`。

## 一、诊断（一次性探针，已删除）

探针输出（gallery()，w360dp-xhdpi，density=2.0，root 720×741，正文列 672px）**修前**：

| 项 | 值 |
| --- | --- |
| `markdown-table-scroll` bounds | `(24,151)-(696,414)`，672×263 |
| `markdown-table-grid` bounds | `(0,151)-(720,414)`，940×263 |
| grid `positionInRoot.x` | **-110** |
| ScrollState value / maxValue | **0.0** / 268.0 |
| 首列单元格 文件 / MarkdownParser.kt | `posInRoot.x = -90`（bounds 左边界 0，被视口左边界 24 裁掉） |
| 末列 说明 | 右边界 720 > 视口 696，右侧硬切 |
| 单元格内 `TextLayoutResult.size.width` | 272（== 列内容宽 136dp×2），**未**小于 textWidth |

**判定：`requiredWidth` 溢出被父级居中放置**（不是 scroll 偏移、不是 padding 重复扣、不是列宽合计失真）。

- `scroll.value == 0`，`offset` 只用 `-scroll.value`，无负偏移写入 → 排除「grid 被整体左移 / 滚动初值非 0」。
- 每列内容宽正好等于该列最宽文本单行宽 → 排除「padding 被重复扣」。
- 偏移量 = −(gridWidth − viewportWidth)/2 = −(940−672)/2 = −134，叠加视口 left 24 得 −110：正是「超宽子节点被容器居中」。
- 独立对照探针（plain Box / Row / wrapContent / Column 均复现）证明：**任何**父容器接到 `requiredWidth` 溢出的子节点都会居中放置它，与表格代码无关。

**第二处缺陷（同一次探针发现）**：`ColumnMinWidth` / `ColumnMaxWidth` 只被比较、从未真正 clamp 应用（80×`x` 实测 600dp ≠ 240dp 上限）。

## 二、已完成的实现修复（`ui/markdown/MarkdownBody.kt`）

1. **网格起点对齐表格容器左边界**：`TableViewport` 由 `Box + Modifier.offset` 改为显式 `Layout`，子节点按 `Constraints.Infinity` 测量（不再被视口压窄/居中），`placeRelative(-scroll.value, 0)`。`scroll` 初值 0，故 grid.left 恒等于 viewport.left。
2. **clamp 真正生效**：`measureColumns` 返回值加 `.coerceIn(ColumnMinWidth, ColumnMaxWidth)`。
3. **溢出不再硬切末列**：新增 `shrinkToFit()`，只从「已达 `ColumnMaxWidth`（本身就在换行）的列」按余量比例回收宽度；单行测得的列（如 `MarkdownParser.kt` 那列）一律不动。gallery 因此由 904px 收成 672px，三列全可见。
4. **横向滑动提示跟随真实可滚动性**：判定由 `overflowing` 改为 `maxScroll > 0`（收窄后 maxScroll=0 时不再谎称可滑动）。
5. 保留语义：同列等宽、start/center/end、窄表铺满正文列、宽表可横滑 + “表格共 N 列，可横向滑动”。

## 三、验证现状

- `com.sam.pidash.ui.markdown.*`（MarkdownTableTest 20 + TableProbeTest 9 + MarkdownParserTest 9 + SyntaxHighlighterTest 9 + MarkdownInlineLinkTest 6）：**全绿**。
- 修前 MarkdownTableTest 实为 18/20（`columnWidthsAreClampedToTheReadableRange`、`startCenterAndEndAlignTheirRealGlyphs` 失败），现已转绿——**与任务描述“29 项全绿”不符，需知悉**。
- 截图已用 `-Proborazzi.test.record=true` 重新生成 `markdown-table.png` / `-dark` / `-large-font`，人工查看 light 版：`文件` 完整、`MarkdownParser.kt` 完整、`说明` 列换行完整、无“可横向滑动”误导提示（该图 maxScroll=0）。

## 四、未完成（下一次开工的唯一下一步）

**第三步的“补真实断言”尚未写入 `MarkdownTableTest.kt`**（因预算用尽）。下一步：在该文件追加下列用例并跑绿——

1. 滚动初值为 0，且第一列表格节点 left 与 grid left 一致（容差 1px）；
2. 对 `gallery()` 每个单元格断言 `TextLayoutResult.size.width <= 单元格内容宽 + 0.5px` 且首/末 glyph bounds 落在单元格内；
3. 宽表在 `scroll=0` 时第一列完整可见。

之后仍需跑回归：`com.sam.pidash.ui.live.TranscriptPreviewTest`、`com.sam.pidash.TextCopyTest`、`com.sam.pidash.ConversationTimelineTest`、`com.sam.pidash.ui.markdown.MarkdownInlineLinkTest`（后者已绿），以及 `:app:assembleDebug --offline`。

临时探针文件已全部删除（`TableClipProbeTest` / `WidthProbeTest` / `OverSizeProbeTest` / `TextFitProbeTest`），主源码内无 `PROBE` 残留。未提交、未发布、未改版本。