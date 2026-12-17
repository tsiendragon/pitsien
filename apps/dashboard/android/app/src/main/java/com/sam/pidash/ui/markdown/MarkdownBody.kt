package com.sam.pidash.ui.markdown

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.sam.pidash.ui.common.CopyTextAction
import com.sam.pidash.ui.common.ImageViewerDialog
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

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
        Column(modifier) {
            blocks.forEachIndexed { index, block ->
                if (index > 0) Spacer(Modifier.height(blockGap(blocks[index - 1], block)))
                Block(block, style, onOpenPath, onOpenUrl)
            }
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

/**
 * Block spacing follows one steady rhythm: 12 dp between major blocks and 8 dp after headings
 * or around list-like blocks. The gap depends only on neighbours, so streaming append is stable.
 */
internal fun blockGap(previous: MdBlock, next: MdBlock): Dp = when {
    next is MdBlock.Heading -> Spacing.md
    previous is MdBlock.Heading -> Spacing.sm
    next is MdBlock.Code || next is MdBlock.Table ||
        previous is MdBlock.Code || previous is MdBlock.Table -> Spacing.md
    previous is MdBlock.Paragraph && next is MdBlock.Paragraph -> Spacing.md
    else -> Spacing.sm
}

/** Cell padding. Vertical padding is the row rhythm; horizontal is what keeps columns apart. */
private val CellPadH = 10.dp
private val CellPadV = 10.dp

/** Measurement bounds, plus the readable floor used when an over-wide table has to shrink. */
private val ColumnMinWidth = 56.dp
private val ColumnMaxWidth = 240.dp
private val ColumnComfortMinWidth = 120.dp

/** 文档标题使用半粗体与明确层级，不只是正文等比放大。 */
internal fun markdownHeadingStyle(style: TextStyle, level: Int): TextStyle {
    val scale = when (level) { 1 -> 1.3f; 2 -> 1.15f; 3 -> 1.05f; else -> 1f }
    return style.copy(
        fontSize = style.fontSize * scale,
        lineHeight = style.lineHeight * scale,
        fontWeight = if (level <= 2) FontWeight.Bold else FontWeight.SemiBold,
    )
}

@Composable
private fun Block(block: MdBlock, style: TextStyle, onOpenPath: (String) -> Unit, onOpenUrl: (String) -> Unit) {
    val quoteLineColor = MaterialTheme.colorScheme.primary.copy(alpha = Tints.Border)
    when (block) {
        is MdBlock.Heading -> InlineText(
            MarkdownParser.inline(block.text),
            markdownHeadingStyle(style, block.level),
            onOpenPath, onOpenUrl,
        )
        is MdBlock.Paragraph -> InlineText(
            MarkdownParser.inline(block.text),
            style.copy(textAlign = TextAlign.Justify),
            onOpenPath,
            onOpenUrl,
            modifier = Modifier.fillMaxWidth(),
        )
        is MdBlock.Image -> MarkdownImageBlock(block.alt, block.url, style)
        is MdBlock.MathBlock -> MathBlockContent(block.tex, style)
        is MdBlock.Code -> if (block.language.equals("mermaid", ignoreCase = true)) {
            MermaidView(block.code, style) { CodeBlock(block) }
        } else {
            CodeBlock(block)
        }
        is MdBlock.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            block.items.forEachIndexed { index, item ->
                if (item.checked == null) {
                    Row(Modifier.padding(start = (item.depth * 12).dp)) {
                        Text(
                            text = if (block.ordered) "${block.start + index}." else "•",
                            style = style, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.widthIn(min = 18.dp),
                        )
                        InlineText(
                            MarkdownParser.inline(item.text),
                            style.copy(textAlign = TextAlign.Justify),
                            onOpenPath,
                            onOpenUrl,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    Row(
                        Modifier.padding(start = (item.depth * 12).dp).semantics(mergeDescendants = true) {
                            // Transcript tasks are history, not controls: expose their state to
                            // TalkBack without an onClick that would pretend the source changed.
                            role = Role.Checkbox
                            toggleableState = if (item.checked) ToggleableState.On else ToggleableState.Off
                            stateDescription = if (item.checked) "已完成" else "未完成"
                        },
                    ) {
                        Text(
                            text = if (item.checked) "☑" else "☐",
                            style = style, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.widthIn(min = 18.dp),
                        )
                        InlineText(
                            MarkdownParser.inline(item.text),
                            style.copy(textAlign = TextAlign.Justify),
                            onOpenPath,
                            onOpenUrl,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        is MdBlock.Quote -> Box(
            Modifier.fillMaxWidth().drawBehind {
                // A drawn rule avoids intrinsic sizing, which cannot measure the synchronous
                // CJK justification container used by the quote's paragraphs and list items.
                drawRect(
                    color = quoteLineColor,
                    size = size.copy(width = 2.dp.toPx()),
                )
            },
        ) {
            Column(
                Modifier.fillMaxWidth().padding(start = Spacing.md),
            ) {
                block.blocks.forEachIndexed { index, child ->
                    if (index > 0) Spacer(Modifier.height(blockGap(block.blocks[index - 1], child)))
                    Block(child, style.copy(color = MaterialTheme.colorScheme.onSurfaceVariant), onOpenPath, onOpenUrl)
                }
            }
        }
        is MdBlock.Table -> TableBlock(block, style, onOpenPath, onOpenUrl)
        MdBlock.Rule -> HorizontalDivider()
    }
}

private const val MAX_REMOTE_IMAGE_BYTES = 8L * 1024 * 1024
private const val MARKDOWN_IMAGE_MAX_PX = 1440
private val MarkdownImageHttp = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(15, TimeUnit.SECONDS)
    .build()

private sealed interface MarkdownImageSource {
    data class Local(val file: File) : MarkdownImageSource
    data class Remote(val url: String, val host: String) : MarkdownImageSource
}

private sealed interface MarkdownImageState {
    data object Waiting : MarkdownImageState
    data object Loading : MarkdownImageState
    data class Ready(val bitmap: ImageBitmap) : MarkdownImageState
    data class Failed(val message: String) : MarkdownImageState
}

private fun markdownImageSource(url: String): MarkdownImageSource? = runCatching {
    when {
        url.startsWith("/") -> MarkdownImageSource.Local(File(url))
        url.startsWith("file://") -> MarkdownImageSource.Local(File(URI(url)))
        url.startsWith("https://") || url.startsWith("http://") -> {
            val uri = URI(url)
            // URI accepts strings such as `https:///a.png`; without a host there is no safe
            // request to make and no useful chip label, so this is an invalid-image fallback.
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
            MarkdownImageSource.Remote(url, host)
        }
        else -> null
    }
}.getOrNull()

/** Local files load on IO; remote bytes are requested only after the reader taps the chip. */
@Composable
private fun rememberMarkdownImage(source: MarkdownImageSource, request: Int): State<MarkdownImageState> =
    produceState<MarkdownImageState>(
        initialValue = if (source is MarkdownImageSource.Local) MarkdownImageState.Loading else MarkdownImageState.Waiting,
        key1 = source,
        key2 = request,
    ) {
        if (source is MarkdownImageSource.Remote && request == 0) return@produceState
        value = MarkdownImageState.Loading
        value = withContext(Dispatchers.IO) {
            try {
                val bytes = when (source) {
                    is MarkdownImageSource.Local -> source.file.readBytes()
                    is MarkdownImageSource.Remote -> downloadMarkdownImage(source.url)
                }
                // Decode bounds before pixels just like the attachment renderer: a 6000 px
                // screenshot must not become a full-size allocation first.
                decodeMarkdownImage(bytes)?.let { MarkdownImageState.Ready(it) }
                    ?: MarkdownImageState.Failed("无法解码图片")
            } catch (cancelled: CancellationException) {
                // Leaving a LazyColumn item cancels its producer; that is not an offline error
                // and must not be turned into a failure card or swallowed coroutine cancellation.
                throw cancelled
            } catch (_: Exception) {
                // A transcript may name a deleted file or an offline host. The URL remains
                // visible in the fallback, so failure never turns into a crash or lost text.
                MarkdownImageState.Failed("图片加载失败，请检查文件或网络")
            }
        }
    }

private fun downloadMarkdownImage(url: String): ByteArray {
    val request = Request.Builder().url(url).build()
    MarkdownImageHttp.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
        val body = response.body ?: throw IOException("empty image")
        body.contentLength().takeIf { it > MAX_REMOTE_IMAGE_BYTES }?.let { throw IOException("image too large") }
        // contentLength is optional and may lie, so the stream itself is capped as well. A
        // malicious chunked response must not grow a transcript bitmap without bound.
        val output = ByteArrayOutputStream()
        val input = body.byteStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > MAX_REMOTE_IMAGE_BYTES) throw IOException("image too large")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}

private fun decodeMarkdownImage(bytes: ByteArray): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val largest = maxOf(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (largest / (sample * 2) >= MARKDOWN_IMAGE_MAX_PX) sample *= 2
    return BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample },
    )?.asImageBitmap()
}

@Composable
private fun MarkdownImageBlock(alt: String, url: String, style: TextStyle, modifier: Modifier = Modifier) {
    val source = remember(url) { markdownImageSource(url) }
    var request by remember(url) { mutableIntStateOf(0) }
    var open by remember(url) { mutableStateOf(false) }
    // Keep the producer's composition position stable even for an unsupported URI: adding
    // one in a later streaming update must not reuse another image's bitmap state.
    val state by if (source == null) {
        remember { mutableStateOf<MarkdownImageState>(MarkdownImageState.Failed("不支持的图片地址")) }
    } else {
        rememberMarkdownImage(source, request)
    }
    if (source == null) {
        ImageFailure(alt, url, "不支持的图片地址", style, modifier)
        return
    }
    val label = alt.ifBlank { "图片" }
    when (val current = state) {
        is MarkdownImageState.Ready -> {
            Image(
                bitmap = current.bitmap,
                contentDescription = alt.takeIf { it.isNotBlank() },
                contentScale = ContentScale.Fit,
                modifier = modifier.fillMaxWidth()
                    .aspectRatio(current.bitmap.width.toFloat() / current.bitmap.height)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { open = true },
            )
            if (open) ImageViewerDialog(current.bitmap) { open = false }
        }
        is MarkdownImageState.Failed -> ImageFailure(label, url, current.message, style, modifier)
        MarkdownImageState.Loading -> ImageStatus(label, "正在加载图片", style, modifier)
        MarkdownImageState.Waiting -> {
            val remote = source as? MarkdownImageSource.Remote
                ?: error("only remote images wait for a tap")
            Column(
                modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = Tints.Block))
                    .clickable { request++ }
                    .padding(Spacing.sm),
            ) {
                Text("$label · ${remote.host}", style = style, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("点按加载远程图片", style = PiType.caption, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun ImageStatus(label: String, status: String, style: TextStyle, modifier: Modifier) {
    Box(
        modifier.fillMaxWidth().height(96.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = Tints.Block), RoundedCornerShape(10.dp))
            .padding(Spacing.sm),
        contentAlignment = Alignment.Center,
    ) {
        Text("$label · $status", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ImageFailure(alt: String, url: String, message: String, style: TextStyle, modifier: Modifier) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = Tints.Block))
            .padding(Spacing.sm),
    ) {
        Text("$alt · $message", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(url, style = PiType.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                .background(scheme.surfaceVariant.copy(alpha = Tints.Tint), Radii.card)
                .border(Hairline, scheme.outline.copy(alpha = Tints.Hairline), Radii.card)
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
                    .padding(horizontal = Spacing.md, vertical = 10.dp),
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
 * header rule and the cell edges line up. When the summed width exceeds the reading column,
 * every column above its readable floor gives back space proportionally. If the floors still
 * do not fit, the table scrolls sideways as a whole, and says so.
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
        // Text grows with accessibility font scale while dp does not. Scale the cap with it so
        // a filename that fits at 100% is not forced to wrap solely because the font is 200%.
        measureColumns(block, style, bold, measurements, ColumnMaxWidth * density.fontScale)
    }
    val floors = remember(block, style, bold, measurer, density, natural) {
        measureColumnFloors(block, style, bold, measurements, natural)
    }
    val total = natural.fold(0.dp) { sum, width -> sum + width }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = maxWidth
        // 表格没有竖线或额外沟槽，网格宽度就是各列宽度之和；是否溢出直接比较正文宽度。
        val overflowing = total > available
        val widths = when {
            total <= 0.dp || !available.value.isFinite() -> natural
            // Too wide: every column above its readable floor contributes proportionally, so
            // one column at the measurement cap cannot be crushed while a slightly narrower
            // neighbour keeps all its width. Narrow columns and each column's floor stay put.
            overflowing -> shrinkToFit(natural, floors, available)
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
                    Row(Modifier.requiredWidth(gridWidth)) {
                        block.header.forEachIndexed { index, cell ->
                            TableCell(cell, widths[index], bold, block.align.getOrNull(index), onOpenPath, onOpenUrl)
                        }
                    }
                    HorizontalDivider(thickness = Hairline, color = scheme.outline.copy(alpha = Tints.Separator))
                    block.rows.forEachIndexed { rowIndex, row ->
                        Row(Modifier.requiredWidth(gridWidth)) {
                            row.forEachIndexed { index, cell ->
                                TableCell(cell, widths[index], style, block.align.getOrNull(index), onOpenPath, onOpenUrl)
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
 * Narrow an over-wide table by sharing the saving between every column that can afford it.
 *
 * Floors are supplied by [measureColumnFloors], so an already narrow column does not move and
 * an unbreakable filename or identifier is not split merely to avoid horizontal scrolling.
 * Wider columns give back their slack in proportion, including columns below [ColumnMaxWidth]:
 * reaching the measurement cap must not make one column absorb the whole overflow. If the
 * saving exceeds all slack, every column stops at its floor and the remaining overflow is
 * handled by the table's horizontal viewport.
 */
internal fun shrinkToFit(clamped: List<Dp>, floors: List<Dp>, available: Dp): List<Dp> {
    require(clamped.size == floors.size) { "Each column needs a floor" }
    val total = clamped.fold(0.dp) { sum, width -> sum + width }
    val excess = total - available
    if (excess <= 0.dp) return clamped
    val slack = clamped.mapIndexed { index, width -> width - floors[index].coerceAtMost(width) }
    val totalSlack = slack.fold(0.dp) { sum, width -> sum + width }
    if (totalSlack <= 0.dp) return clamped
    val factor = (excess.value.toDouble() / totalSlack.value.toDouble()).coerceAtMost(1.0)
    return clamped.mapIndexed { index, width ->
        (width.value.toDouble() - slack[index].value.toDouble() * factor).dp
    }
}

/** Text measurement abstraction, kept internal so tests can count real cell measurements. */
internal fun interface CellWidthMeasurer {
    fun measure(text: String, style: TextStyle): Int
}

/** Unbroken-token measurement uses Compose's no-wrap mode even at accessibility font scales. */
internal fun interface TokenWidthMeasurer {
    fun measure(text: String, style: TextStyle): Int
}

/**
 * Cell widths for one table composition. The measurer and density own the cache lifetime;
 * changing either replaces it, so no static cache or stale density can survive.
 */
internal class TableMeasurements private constructor(
    private val measureText: (AnnotatedString, TextStyle, Boolean) -> Int,
    private val density: Density,
) {
    constructor(measure: CellWidthMeasurer, density: Density) : this(
        { text, style, _ -> measure.measure(text.text, style) }, density,
    )

    constructor(measure: CellWidthMeasurer, density: Density, measureToken: TokenWidthMeasurer) : this(
        { text, style, token ->
            if (token) measureToken.measure(text.text, style) else measure.measure(text.text, style)
        },
        density,
    )

    constructor(measurer: TextMeasurer, density: Density) : this(
        { text, style, token ->
            // Token floors use Compose's no-wrap mode even at accessibility font scales. The
            // unbounded constraint also prevents a long filename being capped by the viewport.
            measurer.measure(
                text, style, softWrap = false, maxLines = 1,
                constraints = if (token) Constraints(maxWidth = Constraints.Infinity) else Constraints(),
            ).size.width
        },
        density,
    )

    private data class Key(val text: String, val style: TextStyle)
    private val widths = mutableMapOf<Key, Int>()
    private val tokenWidths = mutableMapOf<Key, Int>()

    fun measure(text: String, style: TextStyle): Int =
        widths.getOrPut(Key(text, style)) {
            measureText(inlineTextForMeasurement(MarkdownParser.inline(text)), style, false)
        }

    fun measureToken(token: String, style: TextStyle): Int =
        tokenWidths.getOrPut(Key(token, style)) {
            // Tokens have already been extracted from parsed nodes. Measure them literally so
            // Markdown-looking characters inside inline code (for example `foo_bar`) stay text.
            measureText(AnnotatedString(token), style, true)
        }

    fun toDp(px: Int): Dp = with(density) { px.toDp() }
}

/** The visible text and glyph styles emitted by InlineText, without colours or tap metadata. */
private fun inlineTextForMeasurement(inlines: List<MdInline>): AnnotatedString = buildAnnotatedString {
    fun emit(nodes: List<MdInline>, style: SpanStyle?) {
        nodes.forEach { node ->
            when (node) {
                is MdInline.Text -> if (style == null) {
                    append(node.value)
                } else {
                    pushStyle(style); append(node.value); pop()
                }
                is MdInline.Code -> {
                    pushStyle((style ?: SpanStyle()).copy(
                        fontFamily = PiType.codeFamily,
                        fontFeatureSettings = PiType.codeFeatureSettings,
                    ))
                    append(' '); append(node.value); append(' ')
                    pop()
                }
                is MdInline.Strong -> emit(node.children, (style ?: SpanStyle()).copy(fontWeight = FontWeight.Bold))
                is MdInline.Em -> emit(node.children, (style ?: SpanStyle()).copy(fontStyle = FontStyle.Italic))
                is MdInline.Strike -> emit(node.children, (style ?: SpanStyle()).copy(textDecoration = TextDecoration.LineThrough))
                is MdInline.Link -> emit(node.children, style)
                // Inline placeholders need layout-owned InlineTextContent. Their source text is
                // the closest standalone measurement fallback; code and ordinary spans above
                // exactly match the renderer, including its padding spaces and monospace face.
                is MdInline.Math -> append(node.tex)
                is MdInline.Image -> append(node.alt.ifBlank { "图片" })
            }
        }
    }
    emit(inlines, null)
}

/** Visible ASCII runs are unbreakable tokens; whitespace and non-ASCII (including CJK) separate them. */
private val UnbreakableAsciiToken = Regex("[\\x21-\\x7E]+")

/**
 * Readable lower bound for each clamped column. The widest unbreakable token keeps filenames
 * and identifiers on one line; CJK prose contributes no token floor because it may wrap between
 * characters. The same cell cache serves both this and the natural-width measurement.
 */
internal fun measureColumnFloors(
    block: MdBlock.Table,
    cellStyle: TextStyle,
    headerStyle: TextStyle,
    measurements: TableMeasurements,
    clamped: List<Dp>,
): List<Dp> = block.header.indices.map { column ->
    val tokenWidthPx = (listOf(block.header) + block.rows).maxOf { row ->
        val text = row.getOrNull(column).orEmpty()
        val style = if (row === block.header) headerStyle else cellStyle
        widestInlineToken(MarkdownParser.inline(text), style, measurements)
    }
    val tokenFloor = measurements.toDp(tokenWidthPx) + CellPadH * 2
    minOf(clamped[column], maxOf(ColumnComfortMinWidth, tokenFloor))
}

/** Measure the widest visible ASCII run in the style that InlineText gives that run. */
private fun widestInlineToken(
    inlines: List<MdInline>,
    style: TextStyle,
    measurements: TableMeasurements,
): Int = inlines.maxOfOrNull { node ->
    fun widestText(text: String, tokenStyle: TextStyle): Int =
        UnbreakableAsciiToken.findAll(text).maxOfOrNull { token ->
            measurements.measureToken(token.value, tokenStyle)
        } ?: 0

    when (node) {
        is MdInline.Text -> widestText(node.value, style)
        is MdInline.Code -> {
            val codeStyle = style.copy(
                fontFamily = PiType.codeFamily,
                fontFeatureSettings = PiType.codeFeatureSettings,
            )
            UnbreakableAsciiToken.findAll(node.value).maxOfOrNull { token ->
                // Token extraction excludes InlineText's decoration spaces, but its floor must
                // include them: otherwise a 100 dp content box tries to hold a 117 dp token.
                measurements.measureToken(" ${token.value} ", codeStyle)
            } ?: 0
        }
        is MdInline.Strong -> widestInlineToken(
            node.children, style.copy(fontWeight = FontWeight.Bold), measurements,
        )
        is MdInline.Em -> widestInlineToken(
            node.children, style.copy(fontStyle = FontStyle.Italic), measurements,
        )
        is MdInline.Strike -> widestInlineToken(
            node.children, style.copy(textDecoration = TextDecoration.LineThrough), measurements,
        )
        is MdInline.Link -> widestInlineToken(node.children, style, measurements)
        is MdInline.Math -> widestText(node.tex, style)
        is MdInline.Image -> widestText(node.alt, style)
    }
} ?: 0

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
    maxWidth: Dp = ColumnMaxWidth,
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
    measurements.toDp(widestPx).plus(CellPadH * 2).coerceIn(ColumnMinWidth, maxWidth)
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
 * One cell. Width comes from the grid, never from the cell's own content; only the table's
 * horizontal rules separate rows, so no vertical divider is drawn here.
 *
 * The text is asked to fill the cell: `textAlign` only has an effect on a text node that is as
 * wide as its column. Without `fillMaxWidth()` the paragraph shrank to its own glyphs (60 dp
 * header, 17 dp body in the same column) and every alignment looked like `start`.
 */
@Composable
private fun TableCell(
    text: String,
    width: Dp,
    style: TextStyle,
    align: String?,
    onOpenPath: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    Box(
        Modifier.width(width)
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

/**
 * Android's inter-word justification has nothing to stretch in continuous CJK prose. Distribute
 * its remaining space after CJK glyphs and at ordinary word spaces, never inside an ASCII word.
 * Hard line breaks and code glyphs keep their natural advance. Measurement is synchronous and
 * bounded; the original string and every annotation/tap index stay unchanged.
 */
private fun cjkJustifiedText(
    text: AnnotatedString,
    style: TextStyle,
    widthPx: Int,
    density: Density,
    measurer: TextMeasurer,
): AnnotatedString {
    if (widthPx <= 0 || text.isEmpty()) return text
    val codeRanges = text.spanStyles.filter { it.item.fontFamily == PiType.codeFamily }
    fun stretchable(index: Int): Boolean {
        val char = text[index]
        return (char == ' ' || char in '\u2E80'..'\u9FFF' || char in '\uF900'..'\uFAFF') &&
            codeRanges.none { index >= it.start && index < it.end }
    }
    fun measure(spacings: FloatArray): Pair<AnnotatedString, TextLayoutResult> {
        val candidate = if (spacings.all { it == 0f }) text else buildAnnotatedString {
            append(text)
            var start = 0
            while (start < spacings.size) {
                val spacing = spacings[start]
                var end = start + 1
                while (end < spacings.size && spacings[end] == spacing) end++
                if (spacing > 0f) {
                    addStyle(SpanStyle(letterSpacing = with(density) { spacing.toSp() }), start, end)
                }
                start = end
            }
        }
        return candidate to measurer.measure(
            text = candidate,
            style = style,
            softWrap = true,
            constraints = Constraints(maxWidth = widthPx),
        )
    }
    fun justifiableLine(layout: TextLayoutResult, line: Int): Boolean =
        line < layout.lineCount - 1 && text[layout.getLineEnd(line) - 1] != '\n'

    fun residualScore(layout: TextLayoutResult): Float =
        (0 until layout.lineCount - 1).filter { justifiableLine(layout, it) }.maxOfOrNull { line ->
            kotlin.math.abs(widthPx - layout.getLineRight(line))
        } ?: 0f

    var (bestText, bestLayout) = measure(FloatArray(text.length))
    if (bestLayout.lineCount <= 1 || residualScore(bestLayout) < 1f) return bestText
    val original = bestLayout
    val spacings = FloatArray(text.length)
    for (line in 0 until original.lineCount - 1) {
        // One pixel of slack avoids Android's wrap rounding turning an exactly full line into
        // an extra line; the visible edge is still within the justification tolerance.
        val residual = widthPx - original.getLineRight(line) - 1f
        if (residual < 1f || !justifiableLine(original, line)) continue
        val start = original.getLineStart(line)
        val end = original.getLineEnd(line)
        val indices = (start until end).filter(::stretchable)
        // Letter spacing adds advance after its glyph. Exclude only an actual line-end glyph;
        // dropping the last stretchable index unconditionally also loses an internal word space
        // when the line ends in an ASCII word.
        val gaps = indices.filter { it < end - 1 }
        if (gaps.isEmpty()) continue
        val correction = residual / gaps.size
        gaps.forEach { index -> spacings[index] = correction }
        // Keep this original line independent: if the first estimate moves its last character,
        // fit only the characters that actually remain on its rendered line.
        for (iteration in 0 until 3) {
            val (_, candidate) = measure(spacings)
            val actualLine = candidate.getLineForOffset(start)
            if (!justifiableLine(candidate, actualLine)) break
            val remaining = widthPx - candidate.getLineRight(actualLine)
            if (remaining >= 0f && remaining < 2f) break
            val actualEnd = candidate.getLineEnd(actualLine).coerceAtMost(end)
            val actual = (start until actualEnd).filter { stretchable(it) && it < actualEnd - 1 }
            if (actual.isEmpty()) break
            val delta = (remaining - 1f) / actual.size
            actual.forEach { index -> spacings[index] = (spacings[index] + delta).coerceAtLeast(0f) }
            // The line end and characters that moved into a later visual line retain natural advance.
            ((actual.lastOrNull()?.plus(1) ?: start) until end).forEach { index -> spacings[index] = 0f }
        }
    }
    val (candidateText, candidateLayout) = measure(spacings)
    if (candidateLayout.lineCount <= original.lineCount &&
        residualScore(candidateLayout) < residualScore(bestLayout)) {
        bestText = candidateText
        bestLayout = candidateLayout
    }
    return bestText
}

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
    val codeBackground = MaterialTheme.colorScheme.onSurface.copy(alpha = Tints.Tint)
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
    val inlineContent = buildMap {
        // Formulas and images share the placeholder walk, so a paragraph such as
        // "x$ + ![图](a.png)" cannot give both children the same annotation id.
        inlines.flatMapMath().forEachIndexed { index, math ->
            put(MATH_PLACEHOLDER + index, InlineMathContent(math.tex, style, density))
        }
        inlines.flatMapImages().forEachIndexed { index, image ->
            put(IMAGE_PLACEHOLDER + index, InlineTextContent(
                Placeholder(style.fontSize * 8, style.fontSize * 5, PlaceholderVerticalAlign.AboveBaseline),
            ) {
                MarkdownImageBlock(image.alt, image.url, style, Modifier.fillMaxSize())
            })
        }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val tapModifier = if (taps.isEmpty()) Modifier else Modifier.pointerInput(annotated) {
        detectTapGestures { offset ->
            val result = layout ?: return@detectTapGestures
            val index = result.getOffsetForPosition(offset)
            val span = taps.firstOrNull { index in it.start until it.end } ?: return@detectTapGestures
            span.url?.let(onOpenUrl) ?: span.path?.let(onOpenPath)
        }
    }
    val textStyle = withoutFixedLineHeightForInlineMath(
        style,
        hasInlineMath = inlineContent.keys.any { it.startsWith(MATH_PLACEHOLDER) },
    )
    // Justify on MarkdownBody's public style selects our synchronous distribution below. The
    // platform must not also stretch word spaces or the line before a hard break.
    val renderStyle = if (style.textAlign == TextAlign.Justify) {
        textStyle.copy(textAlign = TextAlign.Start)
    } else {
        textStyle
    }
    if (style.textAlign == TextAlign.Justify && inlineContent.isEmpty() && softWrap) {
        val measurer = rememberTextMeasurer()
        BoxWithConstraints(modifier) {
            val widthPx = with(density) { maxWidth.roundToPx() }
            val justified = remember(annotated, renderStyle, maxWidth, density, measurer) {
                cjkJustifiedText(annotated, renderStyle, widthPx, density, measurer)
            }
            Text(
                text = justified,
                style = renderStyle,
                softWrap = true,
                onTextLayout = { layout = it },
                // Keep pointer handling on the Text itself: SelectionContainer consumes child
                // events, so a BoxWithConstraints-level detector would never receive the tap.
                // Natural width keeps a short link's hit bounds on the actual glyphs.
                modifier = tapModifier,
            )
        }
    } else {
        Text(
            text = annotated,
            style = textStyle,
            softWrap = softWrap,
            inlineContent = inlineContent,
            onTextLayout = { layout = it },
            modifier = modifier.then(tapModifier),
        )
    }
}

/** The placeholder id a formula uses inside the paragraph string. */
private const val MATH_PLACEHOLDER = "math"

/** The placeholder id an inline image uses inside the paragraph string. */
private const val IMAGE_PLACEHOLDER = "image"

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

/** Inline images follow the same child order as [buildInline], including nested emphasis. */
private fun List<MdInline>.flatMapImages(): List<MdInline.Image> = buildList {
    fun walk(list: List<MdInline>) {
        list.forEach { node ->
            when (node) {
                is MdInline.Image -> add(node)
                is MdInline.Strong -> walk(node.children)
                is MdInline.Em -> walk(node.children)
                is MdInline.Strike -> walk(node.children)
                is MdInline.Link -> walk(node.children)
                else -> Unit
            }
        }
    }
    walk(this@flatMapImages)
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
    var imageIndex = 0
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
                is MdInline.Image -> {
                    appendInlineContent(IMAGE_PLACEHOLDER + imageIndex, node.alt.ifBlank { "图片" })
                    imageIndex++
                }
                is MdInline.Code -> {
                    pushStyle(SpanStyle(
                        fontFamily = PiType.codeFamily,
                        fontFeatureSettings = PiType.codeFeatureSettings,
                        background = codeBackground,
                    ))
                    append(' '); append(node.value); append(' ')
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