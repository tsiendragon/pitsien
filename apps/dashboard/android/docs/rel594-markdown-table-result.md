# REL594 表格与代码阅读改进（未提交、未发布）

Worktree：`<worktree>`（只改该 worktree；并行历史/Goal/启动/子 Agent 改动未触碰）

## 已完成（代码）

1. `ui/markdown/MarkdownParser.kt`
   - 新增 `MdBlockSpan(block, startLine, endLine)` + `parseSpans()`；`parse()` 行为不变
     （仍返回 `List<MdBlock>`，块相等语义不变）。
   - `splitRow()` 重写为 `internal`：反引号代码段内的 `|` 与 `\\|` 不再当分隔符，尾随
     `|` 不再产生空列。
   - 表格列数归一化：每行按表头列数补齐/截断；`align` 按表头列数补齐。
2. `ui/markdown/MarkdownBody.kt`
   - 表格改为**一个网格**：`measureColumns()` 用 `TextMeasurer` 一次性测量每列最宽单元格
     （表头用 SemiBold 测），clamp 到 56–240 dp；表头与所有数据行共用同一列宽 → 真实对齐。
   - 表格整体横向滚动（`MarkdownTableScrollTag`）；能放下时按比例均分剩余宽度；放不下时
     显示"表格共 N 列，可横向滑动"。
   - 尊重 `:--` / `--:` / `:-:`（`TextAlign`）；网格用 `MarkdownTableGridTag` 供测试量宽。
   - 单元格之间为 `Hairline` 竖线，行间 `Tints.Hairline` 分隔线，表头底色 `Tints.Block`。
   - 代码块：头部显示真实语言 + 真实行数（`lang · N 行`）、复制、运行；正文等宽、语法
     高亮、横滑（`MarkdownCodeBodyTag`）；超过 14 行时限制 264 dp 高并给"展开代码全文/收起代码"。
3. `ui/live/TranscriptPreview.kt`
   - 改为**按块边界裁剪**：用 `parseSpans()` 的花费累加（块行数 + 空行）到 12 行预算，
     输出原始源码行切片（`lines.subList`），因此表格保留完整表头+分隔线+整行，代码块
     永远闭合；不会再出现分隔线被当普通段落的情况。
   - 首个块是表格/代码时不会被拦腰截断（预算内放不下就整体省略）。
   - `TranscriptPreview` 增 `omitted: MdBlock?`；`transcriptPreviewOmission()` 给出
     "表格较长，展开全文查看" / "代码较长，展开全文查看"。
   - 首块是超长段落时保留并按其内截断（段落可截），不产生空预览。
4. `ui/live/NativeTranscriptCards.kt`
   - `compactAssistant` 与普通（非 compact）分支都渲染 `OmittedBlockNotice`（48 dp 可点行，
     点击打开 `MessageContentSheet` / 就地展开）。
   - 用户气泡去掉 trailing `…`（预览已止于块边界）。
5. `ui/live/MessageContentSheet.kt`：**未改**，仍用 `item.text` 全文原文经 `MarkdownBody` 渲染。

## 验证状态

- `:app:compileDebugKotlin --offline`：**通过**。
- 测试：`./gradlew :app:testDebugUnitTest --offline --tests ...` 运行后 73/96 失败，
  **失败原因是环境**：`/tmp` 是 6.3 GB tmpfs 且已用 98%，Robolectric 4.14.1 的
  `librobolectric-nativeruntime.so` 无法初始化
  （`UnsatisfiedLinkError: RenderNodeNatives.nCreate`，所有创建 Activity/View 的用例全挂）。
- 真正需要修的断言：`TranscriptPreviewTest.collapsedLongMessageIsStillAvailableByExpanding`
  （旧断言 `visible` 恰为 12 行，新的按块裁剪对纯文本仍应为 12 行，需复跑确认）。
- 新测试**未编写**（parser 对齐/列数不齐/`\\|`、preview 边界、表格横滑、复制、大字体与暗色
  截图）。`assembleDebug --offline` **未运行**。

## 下一步（供新会话直接执行）

1. 先解决磁盘：清理 `/tmp` 腾出 >2 GB，或把 worktree 复制到 仓库外的本地
   ext4 路径（`/tmp` 是 tmpfs，Robolectric native runtime 需要空间）。
2. 重新跑 `:app:testDebugUnitTest`（Markdown/TranscriptPreview/ConversationTimeline），
   修 `TranscriptPreviewTest` 断言。
3. 新增测试文件 `app/src/test/java/com/sam/pidash/ui/markdown/MarkdownTableTest.kt`
   （含普通表/宽表、`:--`/`--:`/`:-:`、列数不齐、`` `a|b` `` 与 `\\|`、表头与行同宽用
   `MarkdownTableGridTag` 的 `boundsInRoot`、滚动容器比网格窄），以及
   `TranscriptPreviewTest` 追加表格/代码 fence 边界与全文完整用例。
4. 最后 `:app:assembleDebug --offline`。