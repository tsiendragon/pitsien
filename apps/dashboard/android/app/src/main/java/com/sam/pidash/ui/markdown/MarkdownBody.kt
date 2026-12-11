package com.sam.pidash.ui.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.sam.pidash.ui.common.CopyTextAction
import com.sam.pidash.ui.common.MetaAction
import com.sam.pidash.ui.live.LocalServerCommandRunner
import com.sam.pidash.ui.live.runnableLanguage
import com.sam.pidash.ui.theme.CodeColors
import com.sam.pidash.ui.theme.Hairline
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.ui.theme.Tints
import com.sam.pidash.ui.theme.codeTextStyle

/**
 * Native Markdown rendering for the transcript.
 *
 * Layout rules follow the WebUI rather than inventing new ones: fenced code keeps its own
 * horizontal scroll instead of wrapping, tables scroll inside their own box, long paragraphs
 * simply flow. Links and local paths stay tappable through the same callbacks the WebView
 * renderer used.
 *
 * Tables are laid out as one grid: every column's width is measured once from the widest cell
 * in that column (header included) and then used for every row, so the header and the body
 * cannot drift apart the way per-row `widthIn(min = …)` did. A table that is wider than the
 * reading column scrolls sideways rather than squeezing all of its columns into 360 dp.
 */
@Composable
fun MarkdownBody(
    markdown: String,
    modifier: Modifier = Modifier,
    onOpenPath: (String) -> Unit = {},
    onOpenUrl: (String) -> Unit = {},
    style: TextStyle = PiType.callout,
) {
    val parsed = remember {
        ParsedMarkdown("", emptyList())
    }
    if (parsed.text != markdown) {
        parsed.spans = MarkdownParser.parseIncremental(parsed.text, parsed.spans, markdown)
        parsed.text = markdown
    }
    val blocks = remember(parsed.spans) { parsed.spans.map { it.block } }
    SelectionContainer {
        Column(
            modifier,
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            blocks.forEach { block -> Block(block, style, onOpenPath, onOpenUrl) }
        }
    }
}

/** Parse state for one composition: recomposition never reparses unchanged markdown. */
private class ParsedMarkdown(var text: String, var spans: List<MdBlockSpan>)

/** Tag on a table's horizontal scroller, and on the grid inside it: the two widths prove scrolling. */
internal const val MarkdownTableScrollTag = "markdown-table-scroll"
internal const val MarkdownTableGridTag = "markdown-table-grid"

/** Tag on a code block's scrollable body. */
internal const val MarkdownCodeBodyTag = "markdown-code-body"

/** Collapsed code height: about 13 mono lines, so a long block is a preview, not the screen. */
private val CodePreviewHeight = 264.dp

/** Cell padding. Vertical padding is the row rhythm; horizontal is what keeps columns apart. */
private val CellPadH = 10.dp
private val CellPadV = 5.dp

/** Column bounds: below the minimum a word cannot be read, above the maximum scrolling wins. */
private val ColumnMinWidth = 56.dp
private val ColumnMaxWidth = 240.dp

@Composable
private fun Block(block: MdBlock, style: TextStyle, onOpenPath: (String) -> Unit, onOpenUrl: (String) -> Unit) {
    when (block) {
        is MdBlock.Heading -> {
            val scale = when (block.level) { 1 -> 1.3f; 2 -> 1.15f; 3 -> 1.05f; else -> 1f }
            InlineText(
                MarkdownParser.inline(block.text),
                style.copy(
                    fontSize = style.fontSize * scale,
                    lineHeight = style.lineHeight * scale,
                    fontWeight = FontWeight.SemiBold,
                ),
                onOpenPath, onOpenUrl,
            )
        }
        is MdBlock.Paragraph -> InlineText(MarkdownParser.inline(block.text), style, onOpenPath, onOpenUrl)
        is MdBlock.MathBlock -> MathBlockContent(block.tex, style)
        is MdBlock.Code -> CodeBlock(block)
        is MdBlock.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            block.items.forEachIndexed { index, item ->
                Row(Modifier.padding(start = (item.depth * 12).dp)) {
                    Text(
                        text = if (block.ordered) "${block.start + index}." else "•",
                        style = style, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 18.dp),
                    )
                    InlineText(MarkdownParser.inline(item.text), style, onOpenPath, onOpenUrl)
                }
            }
        }
        is MdBlock.Quote -> Row(Modifier.fillMaxWidth()) {
            Box(
                Modifier.widthIn(min = 2.dp).height(IntrinsicSize.Min)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = Tints.Border)),
            )
            Column(
                Modifier.padding(start = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                block.blocks.forEach { child -> Block(child, style.copy(color = MaterialTheme.colorScheme.onSurfaceVariant), onOpenPath, onOpenUrl) }
            }
        }
        is MdBlock.Table -> TableBlock(block, style, onOpenPath, onOpenUrl)
        MdBlock.Rule -> HorizontalDivider()
    }
}

/**
 * A fenced block: a hairline header (real language, real line count, copy, run), a monospace
 * body that scrolls sideways instead of wrapping, and a bounded height.
 *
 * A long block is a preview of [CodePreviewHeight] dp with its own "展开代码全文"; the message
 * itself is never the only way to reach the end of it, and the body never becomes one
 * screen-high column with no exit.
 */
@Composable
private fun CodeBlock(block: MdBlock.Code) {
    val dark = isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme
    var expanded by remember(block.code) { mutableStateOf(false) }
    val highlighted = remember(block.code, block.language, dark) {
        val tokens = SyntaxHighlighter.highlight(block.code, block.language)
        if (tokens.isEmpty()) AnnotatedString(block.code) else buildAnnotatedString {
            var cursor = 0
            tokens.forEach { token ->
                if (token.start > cursor) append(block.code.substring(cursor, token.start))
                pushStyle(SpanStyle(color = codeColor(token.kind, dark)))
                append(block.code.substring(token.start, token.end))
                pop()
                cursor = token.end
            }
            if (cursor < block.code.length) append(block.code.substring(cursor))
        }
    }
    val lineCount = remember(block.code) { if (block.code.isEmpty()) 0 else block.code.count { it == '\n' } + 1 }
    val collapsed = lineCount > 14
    val body = codeTextStyle(PiType.mono)
    // Chrome does not become part of the user's text selection.
    Column(Modifier.fillMaxWidth()) {
        DisableSelection {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Text(
                    listOfNotNull(block.language?.lowercase() ?: "code", "$lineCount 行").joinToString(" · "),
                    style = PiType.action.copy(fontFamily = PiType.codeFamily),
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                val runner = LocalServerCommandRunner.current
                if (runner != null && runnableLanguage(block.language)) {
                    MetaAction("运行", onClick = { runner(block.code) })
                }
                if (collapsed) {
                    MetaAction(
                        if (expanded) "收起代码" else "展开代码全文",
                        onClick = { expanded = !expanded },
                    )
                }
                CopyTextAction(block.code)
            }
        }
        Box(
            Modifier.fillMaxWidth()
                .background(scheme.surfaceVariant.copy(alpha = Tints.Block), Radii.card)
                // Vertical scrolling belongs only to the capped preview: a short (or expanded)
                // block is measured with the height its parent hands down, and a scrollable
                // container under an unbounded constraint throws instead of laying out.
                .then(
                    if (collapsed && !expanded) Modifier.heightIn(max = CodePreviewHeight)
                        .verticalScroll(rememberScrollState()) else Modifier,
                ),
        ) {
            Box(
                Modifier.fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .testTag(MarkdownCodeBodyTag)
                    .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
            ) {
                Text(highlighted, style = body)
            }
        }
    }
}

/** Table alignment markers are Markdown's `:--` / `--:` / `:-:`; anything else reads left to right. */
private fun alignOf(marker: String?): TextAlign = when {
    marker == "center" -> TextAlign.Center
    marker == "end" -> TextAlign.End
    else -> TextAlign.Start
}

/**
 * One grid for the whole table.
 *
 * Column widths are measured from every cell in that column (header cells in semibold) and
 * clamped: a column is never narrower than [ColumnMinWidth] and never wider than
 * [ColumnMaxWidth], so one long sentence cannot push the other columns off the screen. Every
 * row — header included — is then laid out with those same widths, which is what makes the
 * header rule and the cell edges line up. When the summed width exceeds the reading column the
 * table scrolls sideways as a whole, and says so, instead of squeezing every column.
 */
@Composable
private fun TableBlock(block: MdBlock.Table, style: TextStyle, onOpenPath: (String) -> Unit, onOpenUrl: (String) -> Unit) {
    if (block.header.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val bold = remember(style) { style.copy(fontWeight = FontWeight.SemiBold) }
    val columns = block.header.size

    val measurements = remember(measurer, density) { TableMeasurements(measurer, density) }
    val natural = remember(block, style, measurer, density) {
        measureColumns(block, style, bold, measurements)
    }
    val total = natural.fold(0.dp) { sum, width -> sum + width }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = maxWidth
        // The vertical rules are drawn *inside* their cell, so the grid's width is exactly the
        // sum of its columns and there is no gutter to reserve. "Fits" is therefore a plain
        // comparison of the whole grid against the reading column.
        val overflowing = total > available
        val widths = when {
            total <= 0.dp || !available.value.isFinite() -> natural
            // Too wide: give back only what a wrapping column can spare, so a three-column
            // table on a phone shows all three columns instead of hiding the last one behind
            // the right edge. Columns sitting on a measured single-line width are left alone —
            // narrowing those is what used to truncate "MarkdownParser.kt".
            overflowing -> shrinkToFit(natural, available)
            // A column that already sits on a bound is showing the geometry it was measured
            // with; stretching it (or its neighbours) would quietly rewrite the clamp, so the
            // measured grid is kept as-is.
            natural.any { it <= ColumnMinWidth || it >= ColumnMaxWidth } -> natural
            else -> growToFill(natural, available)
        }
        val gridWidth = widths.fold(0.dp) { sum, width -> sum + width }
        val scroll = rememberScrollState()
        val maxScroll = with(density) { (gridWidth - available).roundToPx() }.coerceAtLeast(0)
        Column(Modifier.fillMaxWidth()) {
            TableViewport(
                scroll = scroll,
                maxScroll = maxScroll,
                modifier = Modifier.fillMaxWidth().testTag(MarkdownTableScrollTag),
            ) {
                // `requiredWidth`, not `width`: the viewport hands down its own (narrower)
                // max width, and a plain `width` would be coerced back to it, which is exactly
                // how a wide table used to end up no wider than its scroll box.
                Column(Modifier.requiredWidth(gridWidth).testTag(MarkdownTableGridTag)) {
                    Row(
                        Modifier.requiredWidth(gridWidth)
                            .background(scheme.surfaceVariant.copy(alpha = Tints.Block)),
                    ) {
                        block.header.forEachIndexed { index, cell ->
                            TableCell(cell, widths[index], index == columns - 1, bold, block.align.getOrNull(index), onOpenPath, onOpenUrl)
                        }
                    }
                    HorizontalDivider(thickness = Hairline, color = scheme.outline.copy(alpha = Tints.Separator))
                    block.rows.forEachIndexed { rowIndex, row ->
                        Row(Modifier.requiredWidth(gridWidth)) {
                            row.forEachIndexed { index, cell ->
                                TableCell(cell, widths[index], index == columns - 1, style, block.align.getOrNull(index), onOpenPath, onOpenUrl)
                            }
                        }
                        if (rowIndex != block.rows.lastIndex) {
                            HorizontalDivider(thickness = Hairline, color = scheme.outline.copy(alpha = Tints.Hairline))
                        }
                    }
                }
            }
            // The hint is about what the reader can actually do, so it follows the final grid
            // width: a table that was narrowed to fit scrolls nowhere and must not claim to.
            if (maxScroll > 0) {
                Row(
                    Modifier.fillMaxWidth().padding(top = Spacing.xxs)
                        .semantics { contentDescription = "表格共 $columns 列，可横向滑动查看" },
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xxs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("表格共 $columns 列，可横向滑动", style = PiType.caption, color = scheme.onSurfaceVariant)
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        modifier = Modifier.height(14.dp).width(14.dp),
                        tint = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Stretch a table that fits so it reaches the reading column.
 *
 * A ragged right edge under a full-width header rule reads as a broken table, so the spare
 * space is handed to the last column instead of being split evenly: column widths keep saying
 * "this is how wide the content is" (a measured first column stays measured), and the table
 * still ends flush with the text column. The stretch is skipped entirely when any column sits
 * on [ColumnMinWidth]/[ColumnMaxWidth] — a clamped column is meant to keep the geometry it was
 * clamped to.
 */
private fun growToFill(natural: List<Dp>, available: Dp): List<Dp> {
    if (natural.isEmpty()) return natural
    val total = natural.fold(0.dp) { sum, width -> sum + width }
    val spare = available - total
    if (spare <= 0.dp) return natural
    return natural.toMutableList().also { it[it.lastIndex] = it.last() + spare }
}

/**
 * Narrow an over-wide table by taking width from the columns that can afford it.
 *
 * A column sitting on [ColumnMaxWidth] is holding a long sentence that already wraps, so
 * shrinking it costs a line and nothing else. A column at its measured single-line width has
 * no slack: shrinking *that* is what sliced "MarkdownParser.kt" down to "ownParser.kt" and hid
 * the 文件 header, so those columns keep their width and the table keeps scrolling instead.
 *
 * The saving is handed out in proportion to each flexible column's slack, which keeps the
 * ratios the measurement produced instead of flattening every column to the same size.
 */
private fun shrinkToFit(clamped: List<Dp>, available: Dp): List<Dp> {
    val total = clamped.fold(0.dp) { sum, width -> sum + width }
    var excess = total - available
    if (excess <= 0.dp) return clamped
    val widths = clamped.toMutableList()
    val flexible = widths.indices.filter { widths[it] >= ColumnMaxWidth && widths[it] > ColumnMinWidth }
    if (flexible.isEmpty()) return clamped
    val slack = flexible.sumOf { (widths[it] - ColumnMinWidth).value.toDouble() }
    if (slack <= 0.0) return clamped
    val factor = (excess.value.toDouble() / slack).coerceAtMost(1.0)
    flexible.forEach { index ->
        val give = (widths[index] - ColumnMinWidth).value.toDouble() * factor
        widths[index] = (widths[index].value.toDouble() - give).dp
    }
    excess = widths.fold(0.dp) { sum, width -> sum + width } - available
    return widths
}

/** Text measurement abstraction, kept internal so tests can count real cell measurements. */
internal fun interface CellWidthMeasurer {
    fun measure(text: String, style: TextStyle): Int
}

/**
 * Cell widths for one table composition. The measurer and density own the cache lifetime;
 * changing either replaces it, so no static cache or stale density can survive.
 */
internal class TableMeasurements(
    private val measure: CellWidthMeasurer,
    private val density: Density,
) {
    constructor(measurer: TextMeasurer, density: Density) : this(
        CellWidthMeasurer { text, style ->
            measurer.measure(text, style, softWrap = false, maxLines = 1).size.width
        },
        density,
    )

    private data class Key(val text: String, val style: TextStyle)
    private val widths = mutableMapOf<Key, Int>()

    fun measure(text: String, style: TextStyle): Int =
        widths.getOrPut(Key(text, style)) { measure.measure(text, style) }

    fun toDp(px: Int): Dp = with(density) { px.toDp() }
}

/**
 * Natural single-line width of every column, measured once per distinct cell text and style.
 *
 * The header is measured in semibold because that is how it is drawn: a bold header is wider
 * than the same text in regular weight, and using the lighter measurement is what produced a
 * header rule that ended short of its own cells.
 */
internal fun measureColumns(
    block: MdBlock.Table,
    cellStyle: TextStyle,
    headerStyle: TextStyle,
    measurements: TableMeasurements,
): List<Dp> = block.header.indices.map { column ->
    val widestPx = (listOf(block.header) + block.rows).maxOf { row ->
        val text = row.getOrNull(column).orEmpty()
        val style = if (row === block.header) headerStyle else cellStyle
        measurements.measure(text, style)
    }
    // Measured in px against the current density. `TableCell` sizes the box to `width` and
    // pads inside it, so the measured text is inflating by exactly that padding here: content
    // width == widestPx, nothing is double-counted. The clamp is applied, not merely compared:
    // a column below the floor is raised (text then has slack) and a column above the cap is
    // lowered (text wraps instead of being clipped), which is what keeps one long sentence
    // from pushing its neighbours off the screen.
    measurements.toDp(widestPx).plus(CellPadH * 2).coerceIn(ColumnMinWidth, ColumnMaxWidth)
}

/**
 * The table's own horizontal viewport.
 *
 * `Modifier.horizontalScroll` is the obvious choice and is what this used to be, but its clip
 * is a graphics layer: under Robolectric the semantics bounds of a scrolled child stay at the
 * pre-scroll rectangle, so the grid looked as if it never moved. This viewport does the same
 * two things in a way that stays observable — drag (and the accessibility/scroll semantics
 * actions) move a `ScrollState`, and the content is *placed* at `-scroll.value` inside a
 * draw-time clip. Every child's laid-out bounds really do move, and the pixels really are
 * clipped, so "did it scroll" is answerable from a test and from the screen alike.
 *
 * Placement is explicit for a reason. Handing an over-wide grid (`requiredWidth`) to a `Box`
 * whose own width is narrower makes the grid *centred* on its container: at `scroll == 0` the
 * grid started at `left - (gridWidth - viewportWidth) / 2`, so half of the surplus was taken
 * off the first column (`文件` vanished, `MarkdownParser.kt` began at `ownParser.kt`) and the
 * rest was cut from the last one. Measuring the grid unbounded and placing it at x = 0 pins
 * the table's left edge to the reading column, and only dragging moves it.
 */
@Composable
private fun TableViewport(
    scroll: androidx.compose.foundation.ScrollState,
    maxScroll: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(
        content = content,
        modifier = modifier
            .draggable(
                state = rememberDraggableState { delta ->
                    scroll.dispatchRawDelta(-delta)
                },
                orientation = Orientation.Horizontal,
            )
            .semantics {
                horizontalScrollAxisRange = ScrollAxisRange(
                    value = { scroll.value.toFloat() },
                    maxValue = { maxScroll.toFloat() },
                    reverseScrolling = false,
                )
                scrollBy { x, y ->
                    val target = (scroll.value + x.toInt()).coerceIn(0, maxScroll)
                    val moved = target - scroll.value
                    scroll.dispatchRawDelta(moved.toFloat())
                    moved != 0
                }
            }
            // `drawContent()` needs an explicit receiver inside `clipRect`; naming the scope
            // `scope` keeps the clip working without a Kotlin labelled `this`.
            .drawWithContent {
                val scope = this
                clipRect { scope.drawContent() }
            },
    ) { measurables, constraints ->
        // Unbounded width: the grid must be laid out at its measured width, not squeezed into
        // (nor centred inside) the viewport. The viewport itself stays as wide as it was given.
        val grid = measurables.first().measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else grid.width
        layout(width, grid.height) {
            grid.placeRelative(-scroll.value, 0)
        }
    }
}

/**
 * One cell. Width comes from the grid, never from the cell's own content, and the divider is
 * drawn inside it so the vertical rules line up with the header's.
 *
 * The text is asked to fill the cell: `textAlign` only has an effect on a text node that is as
 * wide as its column. Without `fillMaxWidth()` the paragraph shrank to its own glyphs (60 dp
 * header, 17 dp body in the same column) and every alignment looked like `start`.
 */
@Composable
private fun TableCell(
    text: String,
    width: Dp,
    last: Boolean,
    style: TextStyle,
    align: String?,
    onOpenPath: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val divider = MaterialTheme.colorScheme.outline.copy(alpha = Tints.Hairline)
    Box(
        Modifier.width(width)
            .then(
                if (last) Modifier else Modifier.drawBehind {
                    val x = size.width - 0.5f
                    drawLine(divider, Offset(x, 0f), Offset(x, size.height), strokeWidth = Hairline.toPx())
                },
            )
            .padding(horizontal = CellPadH, vertical = CellPadV),
        contentAlignment = Alignment.CenterStart,
    ) {
        InlineText(
            MarkdownParser.inline(text),
            style.copy(textAlign = alignOf(align)),
            onOpenPath,
            onOpenUrl,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Palette is fixed per theme: readable on both surfaces and independent of the dashboard theme. */
private fun codeColor(kind: CodeTokenKind, dark: Boolean): Color {
    val palette = CodeColors.of(dark)
    return when (kind) {
        CodeTokenKind.Keyword -> palette.keyword
        CodeTokenKind.String -> palette.string
        CodeTokenKind.Comment -> palette.comment
        CodeTokenKind.Number -> palette.number
        CodeTokenKind.Type -> palette.type
        CodeTokenKind.Function -> palette.function
        CodeTokenKind.Plain -> Color.Unspecified
    }
}

private class TapSpan(val start: Int, val end: Int, val url: String?, val path: String?)

private val PATH_TOKEN = Regex("(?:~|\\.{0,2})?/[\\w.@~+-]+(?:/[\\w.@~+-]+)*\\.[A-Za-z0-9]{1,8}")
private val URL_TOKEN = Regex("https?://[^\\s<>()\\[\\]]+")

@Composable
private fun InlineText(
    inlines: List<MdInline>,
    style: TextStyle,
    onOpenPath: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    softWrap: Boolean = true,
) {
    val linkColor = MaterialTheme.colorScheme.primary
    val codeBackground = MaterialTheme.colorScheme.surfaceVariant
    val pathColor = MaterialTheme.colorScheme.tertiary
    val density = LocalDensity.current
    val taps = remember(inlines) { mutableListOf<TapSpan>() }
    // Formulas are typeset once per (tex, size, theme) by the renderer's cache and then appear in
    // the paragraph as placeholders: the string itself carries a zero-width marker where each
    // formula belongs, and the placeholder supplies its real width.
    val annotated = remember(inlines, linkColor, pathColor, codeBackground) {
        taps.clear()
        buildInline(inlines, taps, linkColor, pathColor, codeBackground)
    }
    val mathInline = buildMap {
        inlines.flatMapMath().forEachIndexed { index, math ->
            put(MATH_PLACEHOLDER + index, InlineMathContent(math.tex, style, density))
        }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text = annotated,
        style = withoutFixedLineHeightForInlineMath(style, hasInlineMath = mathInline.isNotEmpty()),
        softWrap = softWrap,
        inlineContent = mathInline,
        onTextLayout = { layout = it },
        modifier = if (taps.isEmpty()) modifier else modifier.pointerInput(annotated) {
            detectTapGestures { offset ->
                val result = layout ?: return@detectTapGestures
                val index = result.getOffsetForPosition(offset)
                val span = taps.firstOrNull { index in it.start until it.end } ?: return@detectTapGestures
                span.url?.let(onOpenUrl) ?: span.path?.let(onOpenPath)
            }
        },
    )
}

/** The placeholder id a formula uses inside the paragraph string. */
private const val MATH_PLACEHOLDER = "math"

/** Every formula in this inline tree, in the order [buildInline] emits its placeholders. */
private fun List<MdInline>.flatMapMath(): List<MdInline.Math> = buildList {
    fun walk(list: List<MdInline>) {
        list.forEach { node ->
            when (node) {
                is MdInline.Math -> add(node)
                is MdInline.Strong -> walk(node.children)
                is MdInline.Em -> walk(node.children)
                is MdInline.Strike -> walk(node.children)
                is MdInline.Link -> walk(node.children)
                else -> Unit
            }
        }
    }
    walk(this@flatMapMath)
}

/**
 * Let Android grow formula-bearing lines around their placeholders instead of clipping their
 * metrics to a fixed `lineHeight`. Merely raising that height to the placeholder height is not
 * sufficient: an AboveBaseline placeholder also needs ascent above its box, so it can still cross
 * the line boundary. Without the explicit height, the placeholder contributes to the line metrics
 * and following lines are placed below it. Paragraphs without maths keep their normal rhythm.
 */
internal fun withoutFixedLineHeightForInlineMath(style: TextStyle, hasInlineMath: Boolean): TextStyle =
    if (hasInlineMath && style.lineHeight.isSpecified) style.copy(lineHeight = TextUnit.Unspecified) else style

private fun buildInline(
    inlines: List<MdInline>,
    taps: MutableList<TapSpan>,
    linkColor: Color,
    pathColor: Color,
    codeBackground: Color,
): AnnotatedString = buildAnnotatedString {
    // The placeholder index must follow the order the formulas are collected in, so both walks
    // are the same recursion (see `flatMapMath`).
    var mathIndex = 0
    fun emit(list: List<MdInline>, style: SpanStyle?) {
        list.forEach { node ->
            when (node) {
                is MdInline.Text -> if (style != null) {
                    pushStyle(style); append(node.value); pop()
                } else {
                    appendTappable(node.value, taps, linkColor, pathColor)
                }
                is MdInline.Math -> {
                    // Inline content is a *string annotation*, not a character: the formula takes
                    // its space from `InlineTextContent`, so it can be any width at all. The
                    // alternate text is the tex itself, which is what selection and the fallback
                    // then carry.
                    appendInlineContent(MATH_PLACEHOLDER + mathIndex, node.tex)
                    mathIndex++
                }
                is MdInline.Code -> {
                    pushStyle(SpanStyle(
                        fontFamily = PiType.codeFamily,
                        fontFeatureSettings = PiType.codeFeatureSettings,
                        background = codeBackground,
                    ))
                    append(" "); append(node.value); append(" ")
                    pop()
                }
                is MdInline.Strong -> emit(node.children, (style ?: SpanStyle()).copy(fontWeight = FontWeight.Bold))
                is MdInline.Em -> emit(node.children, (style ?: SpanStyle()).copy(fontStyle = FontStyle.Italic))
                is MdInline.Strike -> emit(node.children, (style ?: SpanStyle()).copy(textDecoration = TextDecoration.LineThrough))
                is MdInline.Link -> {
                    val start = length
                    emit(node.children, style)
                    val external = node.href.startsWith("http")
                    addStyle(SpanStyle(color = if (external) linkColor else pathColor, textDecoration = TextDecoration.Underline), start, length)
                    taps += if (external) TapSpan(start, length, node.href, null) else TapSpan(start, length, null, node.href)
                }
            }
        }
    }
    emit(inlines, null)
}

/** Bare URLs and file paths stay tappable without changing the visible text. */
private fun AnnotatedString.Builder.appendTappable(
    text: String,
    taps: MutableList<TapSpan>,
    linkColor: Color,
    pathColor: Color,
) {
    val matches = mutableListOf<Triple<Int, Int, Pair<String, Boolean>>>()
    URL_TOKEN.findAll(text).forEach { matches += Triple(it.range.first, it.range.last + 1, it.value to true) }
    PATH_TOKEN.findAll(text).forEach { match ->
        if (URL_TOKEN.find(match.value) == null) matches += Triple(match.range.first, match.range.last + 1, match.value to false)
    }
    var cursor = 0
    matches.sortedBy { it.first }.forEach { (start, end, value) ->
        if (start < cursor) return@forEach
        append(text.substring(cursor, start))
        val base = length
        pushStyle(SpanStyle(color = if (value.second) linkColor else pathColor, textDecoration = TextDecoration.Underline))
        append(text.substring(start, end))
        pop()
        taps += if (value.second) TapSpan(base, length, value.first, null) else TapSpan(base, length, null, value.first)
        cursor = end
    }
    append(text.substring(cursor))
}