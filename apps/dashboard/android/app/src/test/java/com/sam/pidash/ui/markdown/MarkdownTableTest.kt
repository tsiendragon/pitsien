package com.sam.pidash.ui.markdown

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.sam.pidash.ui.theme.PiDashTheme
import com.sam.pidash.ui.theme.PiType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Tables and fenced code, from the parser contract up to the pixels.
 *
 * Three layers, in the order a bug is found: [parseSpans] slices (a preview may only cut
 * between blocks), [MarkdownParser.splitRow] cell splitting (a `|` inside a code span or after
 * a backslash is not a column), and the rendered grid — one measured width per column shared by
 * the header and every row, `:--`/`--:`/`:-:` honoured on real glyph positions, real sideways
 * scrolling when the table is wider than the reading column, tappable links inside a cell, and
 * a code header that states the language and line count it really has.
 *
 * The rendered assertions read node bounds and `TextLayoutResult` boxes rather than "something
 * is on screen": a table whose header and body disagree is still *visible*, it is just wrong.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class MarkdownTableTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var uiContext: Context
    private lateinit var textMeasurer: TextMeasurer

    /* ------------------------------------------------------------------ helpers */

    private fun render(scale: Float = 1f, dark: Boolean = false, markdown: String) {
        compose.setContent {
            uiContext = LocalContext.current
            // A cached measurer retains its first composition's density across tests. This
            // independent oracle must not change MarkdownBody's own rememberTextMeasurer cache.
            textMeasurer = rememberTextMeasurer(cacheSize = 0)
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = scale)) {
                MarkdownPage(dark) { MarkdownBody(markdown) }
            }
        }
        compose.waitForIdle()
    }

    @Composable
    private fun MarkdownPage(dark: Boolean, content: @Composable () -> Unit) {
        PiDashTheme(darkTheme = dark) {
            Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) { content() }
            }
        }
    }

    private fun node(text: String) = compose.onNodeWithText(text, substring = true).fetchSemanticsNode()

    /**
     * The first cell holding [text]. The same text legitimately appears more than once — in the
     * header and again in a data row — and both cells are the same width by construction, so a
     * width assertion reads one of them instead of demanding a single node per string.
     */
    private fun firstNode(text: String) =
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().first()

    /** Left/right edge of a cell's glyphs, relative to that cell's own laid-out width. */
    private fun glyphsIn(text: String): Pair<Rect, Float> {
        val interaction = compose.onNodeWithText(text, substring = true)
        val layout = interaction.textLayoutResult()
        val box = layout.getBoundingBox(0)
        val right = layout.getLineRight(0)
        return Rect(box.left, box.top, right, box.bottom) to layout.size.width.toFloat()
    }

    private fun dp(px: Float) = with(compose.density) { px.toDp() }

    /** Text semantics exclude the cell's 10 dp padding on each side. */
    private fun columnWidth(text: String) =
        (compose.onAllNodesWithText(text, substring = true).get(0).getUnclippedBoundsInRoot().width + 20.dp).value

    private fun copyAction() = compose.onNodeWithText("复制")

    private fun clipboard() = uiContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private fun copied() = clipboard().primaryClip?.getItemAt(0)?.text?.toString()

    private val mixed = """
        | 名称 | 说明 |
        | :--- | ---: |
        | 1 | 短 |
        | 一个较长的一列内容 | 也不算短的一段说明 |
    """.trimIndent()

    /* --------------------------------------------- parseSpans: block-only boundaries */

    @Test fun spansSliceTheSourceOnBlockBoundaries() {
        val doc = """
            | a | b |
            | --- | --- |
            | 1 | 2 |

            ```
            val x = 1
            ```

            收尾段落
        """.trimIndent()
        val lines = doc.split('\n')
        val spans = MarkdownParser.parseSpans(doc)

        assertEquals(3, spans.size)
        // Every span is a contiguous, non-empty line range that replays exactly as that block.
        spans.forEach { span ->
            assertTrue("块区间应非空：$span", span.endLine > span.startLine)
            val replay = MarkdownParser.parse(lines.subList(span.startLine, span.endLine).joinToString("\n"))
            assertEquals(span.block, replay.singleOrNull() ?: replay)
        }
        // The table ends on its last row: the blank separator line is not part of it, so a
        // preview that keeps this span cannot carry a dangling divider or a trailing blank.
        val table = spans[0]
        assertEquals(0, table.startLine)
        assertEquals(3, table.endLine)
        assertTrue(lines.subList(table.startLine, table.endLine).none { it.isBlank() })
        // The fence includes its closing line: `lines.subList` of the span is a closed fence.
        // Three lines — opening fence, body, closing fence — no trailing blank.
        val fence = spans[1]
        assertTrue(lines[fence.endLine - 1].trim().startsWith("```"))
        assertEquals(fence.endLine - fence.startLine, 3)
        // parse() is parseSpans() minus the coordinates — the renderers still agree.
        assertEquals(MarkdownParser.parse(doc), spans.map { it.block })
    }

    @Test fun aParagraphSpanCoversItsContinuationLinesOnly() {
        val spans = MarkdownParser.parseSpans("第一行\n第二行\n\n- a\n- b\n\n# 标题")
        assertEquals(listOf(MdBlockSpan(MdBlock.Paragraph("第一行\n第二行"), 0, 2)), spans.take(1))
        assertEquals(3, spans[1].startLine)
        assertEquals(5, spans[1].endLine)
        assertEquals(6, spans[2].startLine)
    }

    /* ------------------------------------------------------- splitRow: cell splitting */

    @Test fun aPipeInsideACodeSpanDoesNotSplitTheRow() {
        assertEquals(listOf("`a|b`", "c"), MarkdownParser.splitRow("| `a|b` | c |"))
        assertEquals(listOf("``x|y``", "z"), MarkdownParser.splitRow("| ``x|y`` | z |"))
    }

    @Test fun anEscapedPipeStaysInItsCell() {
        assertEquals(listOf("a|b", "c"), MarkdownParser.splitRow("| a\\|b | c |"))
    }

    @Test fun borderPipesNeitherAddNorRemoveAColumn() {
        assertEquals(listOf("a", "b"), MarkdownParser.splitRow("| a | b |"))
        assertEquals(listOf("a", "b"), MarkdownParser.splitRow("a | b"))
        assertEquals(listOf("a", "b", "c"), MarkdownParser.splitRow("| a | b | c"))
        // Two border pipes are not one more empty column.
        assertEquals(2, MarkdownParser.splitRow("|| a | b ||").size)
        // A lone border pipe is one empty cell, not a crash and not two cells.
        assertEquals(listOf(""), MarkdownParser.splitRow("|"))
    }

    @Test fun aRowIsNormalisedToTheHeaderWidth() {
        val table = MarkdownParser.parse(
            """
            | a | b | c |
            | --- | :-: | --: |
            | 1 |
            | 1 | 2 | 3 | 4 | 5 |
            """.trimIndent(),
        ).single() as MdBlock.Table
        assertEquals(3, table.header.size)
        // Short row padded with empty cells, long row dropped past the header: one rectangle.
        assertEquals(listOf(listOf("1", "", ""), listOf("1", "2", "3")), table.rows)
        assertEquals(listOf("start", "center", "end"), table.align)
        // A divider with fewer markers still yields one alignment per header column.
        val ragged = MarkdownParser.parse("| a | b |\n| :-: |\n| 1 | 2 |").single() as MdBlock.Table
        assertEquals(listOf("center", "start"), ragged.align)
    }

    /* ------------------------------------------------- rendered table: real alignment */

    @Test fun headerAndEveryRowShareOneColumnWidth() {
        render(markdown = mixed)
        // Same column, three texts of very different length: identical box, so the header rule
        // and cell edges line up. Width comes from the grid, never from the cell's own text.
        val header = node("名称").boundsInRoot
        val shortCell = node("1").boundsInRoot
        val longCell = node("一个较长的一列内容").boundsInRoot
        listOf(shortCell, longCell).forEach { cell ->
            assertEquals("同列宽度必须一致：$header vs $cell", header.width, cell.width, 1.5f)
            assertEquals("同列左边界必须一致", header.left, cell.left, 1.5f)
        }
        // Different columns really are different widths (measured, not equal shares).
        val otherColumn = node("也不算短的一段说明").boundsInRoot
        assertTrue("列宽应按内容测量：$header vs $otherColumn", otherColumn.width > header.width)
    }

    @Test fun columnWidthsAreClampedToTheReadableRange() {
        val wide = "x".repeat(80)
        render(markdown = "| $wide | b |\n| --- | --- |\n| $wide | c |")
        // 240 dp cap minus the 2×10 dp cell padding: a long cell cannot push other columns away.
        assertEquals(220f, dp(firstNode(wide).boundsInRoot.width).value, 1.5f)
        // 56 dp floor minus padding: a one-character column is still a readable target.
        assertEquals(36f, dp(firstNode("b").boundsInRoot.width).value, 1.5f)
    }

    @Test fun shrinkToFitSharesOverflowAcrossAllColumnsAboveTheirFloors() {
        val fitted = shrinkToFit(
            listOf(56.dp, 240.dp, 220.dp),
            listOf(56.dp, 150.dp, 120.dp),
            336.dp,
        )
        assertEquals(56f, fitted[0].value, 0.01f)
        assertEquals(154.73685f, fitted[1].value, 0.01f)
        assertEquals(125.26315f, fitted[2].value, 0.01f)
        assertEquals(336f, fitted.sumOf { it.value.toDouble() }.toFloat(), 0.01f)

        val stillOverflowing = shrinkToFit(
            listOf(240.dp, 220.dp, 180.dp),
            listOf(150.dp, 120.dp, 120.dp),
            200.dp,
        )
        assertEquals(listOf(150.dp, 120.dp, 120.dp), stillOverflowing)
    }

    @Test fun aSingleWideColumnIsNotCrushedToFitTheScreen() {
        val purpose = "Markdown 源码的分段解析与流式增量处理"
        val existing = "MarkdownParser.kt 与解析状态"
        render(
            markdown = """
                | block | 用途 | 对应现有数据 |
                | --- | --- | --- |
                | record | $purpose | $existing |
            """.trimIndent(),
        )

        val blockWidth = columnWidth("block")
        val purposeWidth = columnWidth(purpose)
        val existingWidth = columnWidth(existing)
        assertTrue("窄列应保持自然宽度：$blockWidth", blockWidth < 120f)
        assertTrue("长中文列不应被独自压到 56 dp：$purposeWidth", purposeWidth >= 110f)
        assertTrue("达到上限的长列应参与收缩：$purposeWidth", purposeWidth < 240f)
        assertTrue("未到上限的中长列也应参与收缩：$existingWidth", existingWidth < 210f)

        val grid = compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode()
        val viewport = compose.onNodeWithTag(MarkdownTableScrollTag).fetchSemanticsNode()
        assertTrue(
            "三列应一起放进正文宽度：${dp(grid.boundsInRoot.width)} > ${dp(viewport.boundsInRoot.width)}",
            grid.boundsInRoot.width <= viewport.boundsInRoot.width + 2f,
        )
        compose.onAllNodesWithText("可横向滑动", substring = true).assertCountEquals(0)
    }

    @Test fun inlineCodeTokensKeepTheirRenderedMonospaceWidth() {
        val purpose = "Markdown 源码的分段解析与流式增量处理"
        val existing = "MarkdownParser.kt 与解析状态"
        render(
            markdown = """
                | block | 用途 | 对应现有数据 |
                | --- | --- | --- |
                | `confirm` | $purpose | $existing |
                | `choice` | 选择一个候选项后继续执行 | choices |
                | `measurement` | 按渲染后的内容测量列宽 | columnWidths |
            """.trimIndent(),
        )

        listOf("confirm", "choice", "measurement").forEach { token ->
            val layout = compose.onNodeWithText(" $token ").textLayoutResult()
            val codeStyle = PiType.callout.copy(
                fontFamily = PiType.codeFamily,
                fontFeatureSettings = PiType.codeFeatureSettings,
            )
            val renderedWidth = dp(textMeasurer.measure(
                AnnotatedString(" $token "), codeStyle, softWrap = false, maxLines = 1,
            ).size.width.toFloat()).value
            val width = columnWidth(token)
            println("inline-code token=$token width=$width rendered=$renderedWidth lines=${layout.lineCount}")
            assertEquals("行内代码 $token 不应折行", 1, layout.lineCount)
            assertTrue(
                "$token 的完整等宽 token 与 padding 必须放进列宽：$width < $renderedWidth + 20",
                width + 0.5f >= renderedWidth + 20f,
            )
            val lastGlyph = layout.getBoundingBox(token.lastIndex + 1)
            assertTrue(
                "$token 的完整单行必须放进文字区域：$lastGlyph / ${layout.size}",
                lastGlyph.right <= layout.size.width + 1f,
            )
        }

        val grid = compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode()
        val viewport = compose.onNodeWithTag(MarkdownTableScrollTag).fetchSemanticsNode()
        println(
            "inline-code table widths: block=${columnWidth("confirm")}, " +
                "purpose=${columnWidth(purpose)}, existing=${columnWidth(existing)}, " +
                "grid=${dp(grid.boundsInRoot.width).value}, viewport=${dp(viewport.boundsInRoot.width).value}",
        )
        if (grid.boundsInRoot.width > viewport.boundsInRoot.width + 2f) {
            compose.onNodeWithText("表格共 3 列，可横向滑动").assertExists()
        } else {
            compose.onAllNodesWithText("可横向滑动", substring = true).assertCountEquals(0)
        }
    }

    @Test fun overflowingTableKeepsAReadableFloorAndScrolls() {
        val headers = (1..5).map { "字段$it" }
        val body = (1..5).map { "第${it}列包含足够长的中文内容，需要保留可读宽度" }
        render(
            markdown = """
                | ${headers.joinToString(" | ")} |
                | --- | --- | --- | --- | --- |
                | ${body.joinToString(" | ")} |
            """.trimIndent(),
        )

        headers.forEach { header ->
            val width = columnWidth(header)
            assertTrue("$header 应停在可读地板：$width", width >= 120f)
        }
        val grid = compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode()
        val viewport = compose.onNodeWithTag(MarkdownTableScrollTag).fetchSemanticsNode()
        assertTrue(
            "所有列到达地板后仍应保留超宽网格：${grid.size.width} vs ${viewport.size.width}",
            grid.size.width > viewport.size.width,
        )
        compose.onNodeWithText("表格共 5 列，可横向滑动").assertExists()

        val before = grid.boundsInRoot.left
        compose.onNodeWithTag(MarkdownTableScrollTag).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        val after = compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode().boundsInRoot.left
        assertTrue("横滑后网格应真的左移：$before → $after", after < before - 1f)
    }

    @Test fun startCenterAndEndAlignTheirRealGlyphs() {
        render(
            markdown = """
                | 左 | 中 | 右 |
                | :--- | :-: | ---: |
                | L | C | R |
            """.trimIndent(),
        )
        // A cell that fills its column is what makes textAlign observable: measure where the
        // glyphs actually are, not just what the style says.
        val (startBox, startWidth) = glyphsIn("L")
        assertEquals("start 列应从左侧开始", 0f, startBox.left, 2f)
        assertTrue("start 列不应贴右：$startBox / $startWidth", startBox.right < startWidth * 0.6f)

        val (centerBox, centerWidth) = glyphsIn("C")
        val centerGap = (centerBox.left + centerBox.right) / 2f - centerWidth / 2f
        assertEquals("center 列应居中：$centerBox / $centerWidth", 0f, centerGap, 3f)

        val (endBox, endWidth) = glyphsIn("R")
        assertEquals("end 列应贴右：$endBox / $endWidth", 0f, endWidth - endBox.right, 2f)
        assertTrue("end 列不应贴左：$endBox", endBox.left > endWidth * 0.4f)
    }

    @Test fun aNarrowTableFillsTheReadingColumnWithoutAScrollHint() {
        render(markdown = mixed)
        val grid = compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode()
        val viewport = compose.onNodeWithTag(MarkdownTableScrollTag).fetchSemanticsNode()
        val root = compose.onRoot().fetchSemanticsNode()
        // The reading column is the root minus the page's 12 dp padding on each side; "fills the
        // column" means the grid reaches both of its edges, not that it also covers the margin.
        val column = root.boundsInRoot.width - with(compose.density) { 24.dp.toPx() }
        assertEquals("放得下时应铺满正文宽度", column, grid.boundsInRoot.width, 2f)
        assertEquals("铺满时不应有可见的滚动余量", viewport.boundsInRoot.width, grid.boundsInRoot.width, 2f)
        compose.onAllNodesWithText("可横向滑动", substring = true).assertCountEquals(0)
    }

    @Test fun aWideTableScrollsSidewaysAndSaysSo() {
        val header = (1..6).joinToString(" | ") { "列$it" } 
        val body = (1..6).joinToString(" | ") { "内容$it" }
        render(markdown = "| $header |\n| --- | --- | --- | --- | --- | --- |\n| $body |")

        val grid = compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode()
        val scroll = compose.onNodeWithTag(MarkdownTableScrollTag).fetchSemanticsNode()
        assertTrue("网格应比滚动容器宽：${grid.size.width} vs ${scroll.size.width}", grid.size.width > scroll.size.width)
        // The reader is told, in words, that the table is wider than the column.
        compose.onNodeWithText("表格共 6 列，可横向滑动").assertExists()

        val before = grid.boundsInRoot.left
        compose.onNodeWithTag(MarkdownTableScrollTag).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        val after = compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode().boundsInRoot.left
        assertTrue("横滑后网格应真的左移：$before → $after", after < before - 1f)
    }

    /**
     * The table must never cover its own glyphs.
     *
     * A regression here is invisible to "is the cell on screen": the grid used to be laid out
     * from x = -110 because its `requiredWidth` overflow was centred by the parent, so the first
     * column showed `ownParser.kt` instead of `MarkdownParser.kt` while every width assertion
     * still passed. These checks read the real text box against the cell that holds it.
     */
    @Test fun noCellDrawsItsTextOutsideItsOwnBox() {
        render(markdown = mixed)
        val grid = compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode()
        assertEquals("网格必须从视口左缘开始，不能被居中溢出", 24f, grid.boundsInRoot.left, 1f)

        listOf("一个较长的一列内容", "也不算短的一段说明").forEach { text ->
            val cell = firstNode(text)
            val glyphs = glyphsIn(text).first
            assertTrue("$text 的文字左侧被裁切：$glyphs", glyphs.left >= -0.5f)
            assertTrue("$text 的文字右侧被裁切：$glyphs / ${cell.boundsInRoot.width}", glyphs.right <= cell.boundsInRoot.width + 0.5f)
        }

        // The first column stays fully inside the viewport at scroll = 0.
        val firstCell = firstNode("1")
        assertTrue("首列应在视口内：${firstCell.boundsInRoot}", firstCell.boundsInRoot.left >= 24f - 1f)
    }

    @Test fun aLinkInsideACellOpensThroughTheSameCallbacks() {
        val opened = mutableListOf<String>()
        val markdown = "| 文档 | 状态 |\n| --- | --- |\n| [指南](https://example.com/guide) | 完成 |"
        compose.setContent {
            uiContext = LocalContext.current
            MarkdownPage(false) { MarkdownBody(markdown, onOpenUrl = { opened += it }) }
        }
        compose.waitForIdle()
        val cell = compose.onNodeWithText("指南")
        val layout = cell.textLayoutResult()
        cell.tapCharAt(layout.charIndexOf("指南"))
        compose.waitForIdle()
        assertEquals(listOf("https://example.com/guide"), opened)
    }

    /* --------------------------------------------------- rendered code: header and copy */

    @Test fun aFenceHeaderStatesItsRealLanguageAndLineCount() {
        render(markdown = "```python\nprint(1)\nprint(2)\nprint(3)\n```")
        compose.onNodeWithText("python · 3 行").assertExists()
        // Copy carries the code alone, without the fences the author typed.
        copyAction().performClick()
        compose.waitForIdle()
        assertEquals("print(1)\nprint(2)\nprint(3)", copied())
    }

    @Test fun anUnlabelledFenceStillReportsItsLineCount() {
        render(markdown = "```\n仅一行\n```")
        compose.onNodeWithText("code · 1 行").assertExists()
    }

    @Test fun aLongFenceIsCappedAndOffersItsFullText() {
        val code = (1..24).joinToString("\n") { "line$it = $it" }
        render(markdown = "```kotlin\n$code\n```")
        val body = compose.onNodeWithTag(MarkdownCodeBodyTag)
        // Collapsed: the viewport is capped, the content behind it is not — the tail is really
        // out of sight, which is why the door has to exist.
        val cappedPx = with(compose.density) { 264.dp.toPx() }
        assertTrue("折叠高度应封顶：${body.fetchSemanticsNode().boundsInRoot.height}", body.fetchSemanticsNode().boundsInRoot.height <= cappedPx + 2f)
        assertTrue("内容应比视口高", body.getUnclippedBoundsInRoot().height > 264.dp + 1.dp)

        compose.onNodeWithText("展开代码全文").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("收起代码").assertExists()
        // Expanded: the same node is no longer clipped by the capped viewport.
        val expandedHeight = body.fetchSemanticsNode().boundsInRoot.height
        assertTrue("展开后应看到全文高度：$expandedHeight", expandedHeight > cappedPx + 24f)
        assertEquals(body.getUnclippedBoundsInRoot().height.value.toDouble(), dp(expandedHeight).value.toDouble(), 2.0)

        // Copy is the whole code even while the body was capped.
        copyAction().performClick()
        compose.waitForIdle()
        assertEquals(code, copied())

        compose.onNodeWithText("收起代码").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("展开代码全文").assertExists()
        assertTrue(compose.onNodeWithTag(MarkdownCodeBodyTag).fetchSemanticsNode().boundsInRoot.height <= cappedPx + 2f)
    }

    @Test fun aShortFenceHasNoExpandDoor() {
        render(markdown = "```bash\necho hi\n```")
        compose.onAllNodesWithText("展开代码全文").assertCountEquals(0)
        compose.onNodeWithText("bash · 1 行").assertExists()
    }

    /* -------------------------------------------------------------- golden screenshots */

    private fun gallery() = """
        ## 表格与代码

        单元格可以带 `行内代码` 和 [链接](https://example.com/doc)。

        | 文件 | 变更 | 说明 |
        | :--- | :-: | ---: |
        | MarkdownParser.kt | +42 | 按块边界裁剪，表格不再被切成两半 |
        | MarkdownBody.kt | +180 | 统一列宽 + 横向滑动 |
        | TranscriptPreview.kt | +21 | 代码块永远闭合 |

        ```kotlin
        fun preview(text: String): TranscriptPreview =
            MarkdownParser.parseSpans(text)
                .fold(TranscriptPreview("", false, 0)) { acc, span -> acc + span }
        ```
    """.trimIndent()

    @Test fun filenamesKeepTheirUnbreakableSingleLineWidth() {
        render(markdown = gallery())
        val filenames = listOf("MarkdownParser.kt", "MarkdownBody.kt", "TranscriptPreview.kt")
        val widths = filenames.map { filename ->
            val interaction = compose.onNodeWithText(filename)
            val layout = interaction.textLayoutResult()
            assertEquals("$filename 不应被拆成两行", 1, layout.lineCount)
            val lastGlyph = layout.getBoundingBox(filename.lastIndex)
            assertTrue(
                "$filename 的完整单行必须放进文字区域：$lastGlyph / ${layout.size}",
                lastGlyph.right <= layout.size.width + 1f,
            )
            assertTrue(
                "$filename 列宽必须包含完整单行与左右 padding",
                columnWidth(filename) + 0.5f >= dp(layout.getLineRight(0)).value + 20f,
            )
            columnWidth(filename)
        }
        assertEquals("同一文件名列必须共享宽度", widths.first(), widths.last(), 0.01f)
        println("default table widths: file=${widths.first()}, change=${columnWidth("+42")}, description=${columnWidth("说明")}")
        assertTrue("token 地板应高于纯中文列的 120 dp：${widths.first()}", widths.first() > 120f)
        compose.onAllNodesWithText("可横向滑动", substring = true).assertCountEquals(0)
    }

    @Test fun filenamesStayWholeAtLargeFontAndAllowScrolling() {
        render(scale = 2f, markdown = gallery())
        listOf("MarkdownParser.kt", "MarkdownBody.kt", "TranscriptPreview.kt").forEach { filename ->
            val layout = compose.onNodeWithText(filename).textLayoutResult()
            println("large-font filename=$filename width=${columnWidth(filename)} textWidth=${dp(layout.size.width.toFloat()).value} lines=${layout.lineCount}")
            assertEquals("大字体下 $filename 仍应保持单行", 1, layout.lineCount)
        }
        val grid = compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode()
        val viewport = compose.onNodeWithTag(MarkdownTableScrollTag).fetchSemanticsNode()
        println("large-font table widths: file=${columnWidth("MarkdownParser.kt")}, change=${columnWidth("+42")}, description=${columnWidth("说明")}, grid=${dp(grid.boundsInRoot.width).value}, viewport=${dp(viewport.boundsInRoot.width).value}")
        if (grid.boundsInRoot.width > viewport.boundsInRoot.width + 2f) {
            compose.onNodeWithText("表格共 3 列，可横向滑动").assertExists()
        } else {
            compose.onAllNodesWithText("可横向滑动", substring = true).assertCountEquals(0)
        }
    }

    @Test fun tableAndCodeScreenshot() {
        render(markdown = gallery())
        compose.onRoot().captureRoboImage("src/test/screenshots/markdown-table.png")
    }

    @Test fun tableAndCodeDarkScreenshot() {
        render(dark = true, markdown = gallery())
        compose.onRoot().captureRoboImage("src/test/screenshots/markdown-table-dark.png")
    }

    @Test fun tableAndCodeLargeFontScreenshot() {
        // 200 % font scale is the stress case: measured columns, wrapping cells and the capped
        // code viewport all have to survive it.
        render(scale = 2f, markdown = gallery())
        compose.onRoot().captureRoboImage("src/test/screenshots/markdown-table-large-font.png")
    }

    @Test fun scrollingCodeScreenshot() {
        val code = (1..24).joinToString("\n") { "line$it = compute($it) // 注释 $it" }
        render(markdown = "### 长代码\n\n```kotlin\n$code\n```")
        compose.onRoot().captureRoboImage("src/test/screenshots/markdown-code-collapsed.png")
        compose.onNodeWithText("展开代码全文").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/markdown-code-expanded.png")
    }
}