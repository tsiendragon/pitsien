package com.sam.pidash.ui.markdown

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration

/** A visible character range that opens either an external URL or a local path. */
internal class TapSpan(val start: Int, val end: Int, val url: String?, val path: String?)

/** Kept identical for prose, inline/fenced code, user bubbles and detail text. */
private val PATH_TOKEN = Regex("(?:~|\\.{0,2})?/[\\w.@~+-]+(?:/[\\w.@~+-]+)*\\.[A-Za-z0-9]{1,8}")
private val URL_TOKEN = Regex("https?://[^\\s<>()\\[\\]]+")

private fun tappableMatches(text: String): List<Triple<Int, Int, Pair<String, Boolean>>> {
    val matches = mutableListOf<Triple<Int, Int, Pair<String, Boolean>>>()
    URL_TOKEN.findAll(text).forEach { matches += Triple(it.range.first, it.range.last + 1, it.value to true) }
    PATH_TOKEN.findAll(text).forEach { match ->
        if (URL_TOKEN.find(match.value) == null) matches += Triple(match.range.first, match.range.last + 1, match.value to false)
    }
    return matches.sortedBy { it.first }
}

/** Appends [text] verbatim and decorates only the ranges the shared token expressions match. */
internal fun AnnotatedString.Builder.appendTappable(
    text: String,
    taps: MutableList<TapSpan>,
    linkColor: Color? = null,
    pathColor: Color? = null,
) {
    var cursor = 0
    tappableMatches(text).forEach { (start, end, value) ->
        if (start < cursor) return@forEach
        append(text.substring(cursor, start))
        val base = length
        pushStyle(SpanStyle(
            color = if (value.second) linkColor ?: Color.Unspecified else pathColor ?: Color.Unspecified,
            textDecoration = TextDecoration.Underline,
        ))
        append(text.substring(start, end))
        pop()
        taps += if (value.second) TapSpan(base, length, value.first, null) else TapSpan(base, length, null, value.first)
        cursor = end
    }
    append(text.substring(cursor))
}

/** Adds bare-token ranges at their original offsets, preserving all existing syntax spans. */
internal fun tappableText(
    source: AnnotatedString,
    linkColor: Color? = null,
    pathColor: Color? = null,
): Pair<AnnotatedString, List<TapSpan>> {
    val taps = mutableListOf<TapSpan>()
    val annotated = buildAnnotatedString {
        append(source)
        var cursor = 0
        tappableMatches(source.text).forEach { (start, end, value) ->
            if (start < cursor) return@forEach
            addStyle(
                SpanStyle(
                    color = if (value.second) linkColor ?: Color.Unspecified else pathColor ?: Color.Unspecified,
                    textDecoration = TextDecoration.Underline,
                ),
                start,
                end,
            )
            taps += if (value.second) TapSpan(start, end, value.first, null) else TapSpan(start, end, null, value.first)
            cursor = end
        }
    }
    return annotated to taps
}

/** Plain, selectable text with the same path/URL recognition as Markdown. */
@Composable
internal fun TappableText(
    text: String,
    style: TextStyle,
    color: Color,
    onOpenPath: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    tokenLinkColor: Color? = MaterialTheme.colorScheme.primary,
    tokenPathColor: Color? = MaterialTheme.colorScheme.tertiary,
) {
    val tappable = remember(text, tokenLinkColor, tokenPathColor) {
        tappableText(AnnotatedString(text), tokenLinkColor, tokenPathColor)
    }
    TappableText(
        tappable = tappable,
        style = style,
        color = color,
        onOpenPath = onOpenPath,
        onOpenUrl = onOpenUrl,
        modifier = modifier,
    )
}

/** Shared glyph hit-testing; [detectTapGestures] leaves drags to a parent scroller. */
internal fun Modifier.tapSpans(
    taps: List<TapSpan>,
    annotated: AnnotatedString,
    layout: () -> TextLayoutResult?,
    onOpenPath: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
): Modifier = if (taps.isEmpty()) this else pointerInput(annotated) {
    detectTapGestures { offset ->
        val result = layout() ?: return@detectTapGestures
        val index = result.getOffsetForPosition(offset)
        val span = taps.firstOrNull { index in it.start until it.end } ?: return@detectTapGestures
        span.url?.let(onOpenUrl) ?: span.path?.let(onOpenPath)
    }
}

@Composable
internal fun TappableText(
    tappable: Pair<AnnotatedString, List<TapSpan>>,
    style: TextStyle,
    color: Color = Color.Unspecified,
    onOpenPath: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    softWrap: Boolean = true,
) {
    val (annotated, taps) = tappable
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val tapModifier = Modifier.tapSpans(taps, annotated, { layout }, onOpenPath, onOpenUrl)
    Text(
        text = annotated,
        style = style,
        color = color,
        softWrap = softWrap,
        onTextLayout = { layout = it },
        modifier = modifier.then(tapModifier),
    )
}
