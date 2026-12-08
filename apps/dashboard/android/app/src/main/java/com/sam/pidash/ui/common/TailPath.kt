package com.sam.pidash.ui.common

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow

/** Return the full path followed by progressively shorter, ellipsis-prefixed tails. */
fun tailPathCandidates(path: String): List<String> {
    val normalized = path.trimEnd('/')
    if (normalized.isEmpty()) return listOf(if (path.isEmpty()) "" else "/")
    val segments = normalized.split('/').filter { it.isNotEmpty() }
    if (segments.isEmpty()) return listOf(normalized)
    return buildList {
        add(normalized)
        for (first in 1 until segments.size) {
            add("…/" + segments.subList(first, segments.size).joinToString("/"))
        }
        if (segments.size > 1) add(segments.last())
    }
}

/** Select the longest tail that fits, falling back to the final segment at any narrower width. */
fun selectTailPath(path: String, availableWidth: Float, measure: (String) -> Float): String {
    val candidates = tailPathCandidates(path)
    return candidates.firstOrNull { measure(it) <= availableWidth } ?: candidates.last()
}

/** Draw a path tail-first while exposing the untrimmed value to accessibility services. */
@Composable
fun TailPathText(
    path: String,
    modifier: Modifier = Modifier,
    style: TextStyle,
    color: Color,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier) {
        val availableWidth = with(density) { maxWidth.toPx() }
        val text = remember(path, availableWidth, style, measurer) {
            selectTailPath(path, availableWidth) { candidate ->
                measurer.measure(candidate, style, softWrap = false, maxLines = 1).size.width.toFloat()
            }
        }
        Text(
            text = text,
            style = style,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { contentDescription = path },
        )
    }
}
