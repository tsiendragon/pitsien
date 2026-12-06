package com.sam.pidash.ui.markdown

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertTrue
import org.junit.Assert.fail

/**
 * Test-only bridge from a rendered `Text` node to the layout the app itself hit-tests with.
 *
 * `MarkdownBody` paints each paragraph as one `AnnotatedString`, so links are not separate
 * nodes and cannot be tapped by node matcher. They are still real glyph ranges, and the
 * tap handler resolves a tap through `TextLayoutResult.getOffsetForPosition`. This helper
 * reads that same `TextLayoutResult` back through the standard Compose semantics action
 * (no test-only production API), so a test can aim at a real character instead of guessing.
 */
internal fun SemanticsNodeInteraction.textLayoutResult(): TextLayoutResult {
    val node = fetchSemanticsNode()
    val action = node.config.getOrElseNullable(SemanticsActions.GetTextLayoutResult) { null }
    val results = mutableListOf<TextLayoutResult>()
    val invoke: ((MutableList<TextLayoutResult>) -> Boolean)? = action?.action
    assertTrue("文本节点没有 GetTextLayoutResult，无法定位真实字形", invoke != null)
    assertTrue("GetTextLayoutResult 取布局失败", invoke!!.invoke(results))
    assertTrue("GetTextLayoutResult 没有返回布局", results.isNotEmpty())
    return results.first()
}

/** Index of the first character of [text] in what was really laid out (the AnnotatedString). */
internal fun TextLayoutResult.charIndexOf(text: String, occurrence: Int = 0): Int {
    val rendered = layoutInput.text.toString()
    var index = -1
    var cursor = 0
    repeat(occurrence + 1) {
        index = rendered.indexOf(text, cursor)
        if (index < 0) fail("渲染文本里没有第 ${occurrence + 1} 处「$text」：$rendered")
        cursor = index + text.length
    }
    return index
}

/**
 * A point that really lies inside the glyph of [index]: a quarter into its box.
 *
 * Not the box centre on purpose. Hit testing snaps a tap to the nearest text cursor, so the
 * last glyph of a line has its own centre sitting exactly on the trailing cursor boundary — a
 * tap there resolves to the index *after* the glyph. A quarter into the box is strictly between
 * the two cursors that bracket the glyph, which is where a reader's finger actually lands.
 */
internal fun TextLayoutResult.glyphPoint(index: Int): Offset {
    val box = getBoundingBox(index)
    return Offset(box.left + (box.right - box.left) / 4f, (box.top + box.bottom) / 2f)
}

/** Taps the glyph at [index]. The node is not needed: the offset is node-local. */
internal fun SemanticsNodeInteraction.tapCharAt(index: Int) {
    val offset = textLayoutResult().glyphPoint(index)
    performTouchInput { click(offset) }
}