package com.sam.pidash.ui.markdown

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/** Activity-owned typesetter. Standalone compositions without a host show the raw tex. */
val LocalMathRenderer = compositionLocalOf<MathRenderer?> { null }

/** Tag on a display formula's viewport, and on the formula itself: the two prove the centring. */
internal const val MathBlockScrollTag = "math-block-scroll"
internal const val MathBlockTag = "math-block"

/** Tag of the inline placeholder's content, so a test can find the formula inside a paragraph. */
internal const val MathInlineTag = "math-inline"

/**
 * How many frames a pending typeset is retried before the formula is considered unavailable.
 *
 * The WebView answers within a frame or two on a device; the ceiling exists so a typesetter that
 * never answers (no JavaScript, a Robolectric shadow) settles on the readable fallback instead of
 * asking forever.
 */
private const val MaxPendingFrames = 240

/**
 * Typeset [request], re-asking on the next frame while the answer is still pending.
 *
 * The cache in front of the renderer is what keeps this cheap: a resolved formula returns
 * immediately, so the retry loop is only active during the very first render of a formula — and a
 * formula that scrolls back into view is a cache hit, never a new WebView pass.
 */
@Composable
private fun rememberMathLayout(request: MathRequest): MathLayout {
    val renderer = LocalMathRenderer.current ?: return failedLayout(request)
    var attempt by remember(renderer, request) { mutableIntStateOf(0) }
    var layout by remember(renderer, request) { mutableStateOf(renderer.render(request)) }
    if (layout.pending && attempt < MaxPendingFrames) {
        LaunchedEffect(renderer, request, attempt) {
            delay(16)
            layout = renderer.render(request)
            attempt++
        }
    }
    // Out of retries: keep the reserved box and draw the raw tex in it.
    return if (layout.pending && attempt >= MaxPendingFrames) failedLayout(request) else layout
}

/**
 * The visible body of a formula: the bitmap when it typeset, the raw tex when it did not.
 *
 * The fallback is not an error screen — it is the same formula, readable, in monospace. A reader
 * can still copy the LaTeX, and the line never collapses to an empty gap.
 */
@Composable
private fun MathContent(layout: MathLayout, style: TextStyle, modifier: Modifier = Modifier) {
    val bitmap = layout.bitmap
    if (bitmap != null && !layout.failed) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = layout.request.tex,
            modifier = modifier,
            filterQuality = FilterQuality.High,
        )
    } else {
        // The reserved box was measured for one line, so the fallback must stay one line inside it:
        // wrapping would spill rows past the box and over the prose below, and drawing wide would
        // run under the neighbouring words. Ellipsis is the honest signal that the fallback is
        // wider than the box; the full tex is still selectable and copyable.
        Box(modifier.clipToBounds()) {
            Text(
                text = layout.request.tex,
                style = style.copy(fontFamily = FontFamily.Monospace),
                softWrap = false,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * The request for a formula drawn at [fontSizePx] device pixels in the current theme.
 *
 * Every field of [MathRequest] that can change a pixel is derived here, so the cache key and the
 * drawing agree by construction: the size is in physical pixels (already including the user's
 * font scale) and the colour is the one the surrounding text uses.
 */
@Composable
private fun rememberMathRequest(tex: String, display: Boolean, fontSizePx: Float, color: Color): MathRequest {
    val scheme = MaterialTheme.colorScheme
    // `surface` is what the transcript is painted on; `dark` only disambiguates the cache.
    val dark = scheme.surface.luminance() < 0.5f
    val argb = color.toArgb()
    return remember(tex, display, fontSizePx, dark, argb) {
        MathRequest(tex = tex, display = display, fontSizePx = fontSizePx, dark = dark, color = argb)
    }
}

private fun Color.luminance(): Float = 0.299f * red + 0.587f * green + 0.114f * blue

/**
 * One inline formula, sized as a text placeholder.
 *
 * The placeholder is what ties a formula to the surrounding line: it occupies real advance width,
 * and reserves both the ascent and the descent of the raster. AboveBaseline alone puts the
 * bottom of the bitmap (including its descent) where its internal CSS baseline should be.
 *
 * The paragraph leaves its line height unspecified when this placeholder is present, allowing
 * Android to grow that line around the formula rather than drawing it over neighbouring prose.
 */
@Composable
internal fun InlineMathContent(tex: String, style: TextStyle, density: Density): InlineTextContent {
    val fontSizePx = with(density) { style.fontSize.toPx() }
    val request = rememberMathRequest(tex, display = false, fontSizePx = fontSizePx, color = MaterialTheme.colorScheme.onSurface)
    val layout = rememberMathLayout(request)
    val baseline = layout.inlineBaselinePx
    // TextCenter is anchored to the span font's (integer ascent + descent)/2, NOT the
    // centre of the whole line. Pad the shorter side until the raster's CSS baseline
    // lands on that font's baseline. The padding participates in line breaking/metrics.
    val shift = if (baseline == null) 0 else {
        val typeface = LocalFontFamilyResolver.current.resolve(style.fontFamily,
            style.fontWeight ?: FontWeight.Normal,
            style.fontStyle ?: FontStyle.Normal).value as Typeface
        val textCenter = remember(typeface, fontSizePx) {
            val fm = Paint().apply { this.typeface = typeface; textSize = fontSizePx }.fontMetricsInt
            (fm.ascent + fm.descent) / 2f
        }
        (layout.heightPx / 2f - baseline - textCenter).roundToInt()
    }
    // Android PlaceholderSpan converts sp linearly even when TextStyle uses Android 14's
    // nonlinear font scaling. em uses the actual span paint size in both directions.
    val width = (layout.widthPx / fontSizePx).em
    val height = ((layout.heightPx + 2 * abs(shift)) / fontSizePx).em
    val widthDp = with(density) { layout.widthPx.toDp() }
    val heightDp = with(density) { layout.heightPx.toDp() }
    return InlineTextContent(
        Placeholder(
            width = width,
            height = height,
            placeholderVerticalAlign = if (baseline == null) PlaceholderVerticalAlign.AboveBaseline
                else PlaceholderVerticalAlign.TextCenter,
        ),
    ) {
        Box(Modifier.testTag(MathInlineTag).clipToBounds()) {
            MathContent(layout, style, Modifier.offset { IntOffset(0, 2 * shift.coerceAtLeast(0)) }.size(widthDp, heightDp))
        }
    }
}

/**
 * A display formula: its own row, centred, scrolling sideways when it is wider than the column.
 *
 * Centring and scrolling have to coexist, so the formula is measured with an unbounded width and
 * then *placed*: centred while it fits, pinned to the left edge (and dragged) while it does not.
 * No `horizontalScroll` modifier is used — its clip is a graphics layer and under Robolectric the
 * semantics bounds then stay at the pre-scroll rectangle; the same trap the table viewport
 * documents in [MarkdownBody].
 */
@Composable
internal fun MathBlockContent(tex: String, style: TextStyle, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    // Display maths is drawn a little larger than the prose it sits under, the way a typeset
    // equation is. The ratio is fixed so the cache key stays useful across paragraphs.
    val fontSizePx = with(density) { style.fontSize.toPx() } * 1.1f
    val request = rememberMathRequest(tex, display = true, fontSizePx = fontSizePx, color = MaterialTheme.colorScheme.onSurface)
    val layout = rememberMathLayout(request)
    BoxWithConstraints(modifier.fillMaxWidth().testTag(MathBlockScrollTag)) {
        val viewportPx = constraints.maxWidth
        // The drawn content is exactly the measured box, never the fallback text's own wrap width:
        // centring and scrolling both work off `layout.widthPx`, so the content has to agree with
        // it. A formula wider than the column therefore starts at its left edge and scrolls.
        val contentWidth = with(density) { layout.widthPx.toDp() }
        val maxScroll = (layout.widthPx - viewportPx).coerceAtLeast(0)
        var offset by remember(layout.widthPx, viewportPx) { mutableFloatStateOf(0f) }
        MathViewport(
            offset = { offset },
            maxOffset = maxScroll,
            modifier = Modifier.fillMaxWidth()
                .draggable(
                    state = rememberDraggableState { delta ->
                        offset = (offset - delta).coerceIn(0f, maxScroll.toFloat())
                    },
                    orientation = Orientation.Horizontal,
                )
                .semantics {
                    horizontalScrollAxisRange = ScrollAxisRange(
                        value = { offset },
                        maxValue = { maxScroll.toFloat() },
                        reverseScrolling = false,
                    )
                },
        ) {
            MathContent(layout, style, Modifier.width(contentWidth).testTag(MathBlockTag))
        }
    }
}

/**
 * The display formula's viewport: measures the formula unbounded and places it centred, or at
 * `-offset` when it does not fit.
 *
 * The viewport keeps its parent's width and the formula's height, so a wide formula never widens
 * the transcript column and a narrow one still occupies (and is centred in) the full row.
 */
@Composable
private fun MathViewport(
    offset: () -> Float,
    maxOffset: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val child = measurables.first().measure(
            constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity, minHeight = 0),
        )
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else child.width
        layout(width, child.height) {
            // Centred while it fits, pinned at x = 0 while it does not: a formula wider than the
            // column must start at its own first character, not half a screen into it.
            val x = if (maxOffset <= 0) (width - child.width) / 2 else -offset().roundToInt()
            child.placeRelative(x, 0)
        }
    }
}