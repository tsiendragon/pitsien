package com.sam.pidash.ui.live

import com.sam.pidash.ui.markdown.MarkdownParser
import com.sam.pidash.ui.markdown.MdBlock
import com.sam.pidash.ui.markdown.MdBlockSpan

internal const val PREVIEW_LINES = 12
internal const val PREVIEW_CHARS = 1200

private data class OpenMath(val delimiter: String, val start: Int)

/**
 * Take at most [maxChars] without leaving a formula opener in the preview.
 *
 * Only a real cut is changed. If that cut lands inside math, the prefix retreats to the opener;
 * callers add their own ellipsis outside the formula. Dollars in inline/fenced code and escaped
 * delimiters are not math. This deliberately recognizes delimiters, not undelimited LaTeX.
 */
internal fun markdownPreviewPrefix(text: String, maxChars: Int): String {
    require(maxChars >= 0)
    if (text.length <= maxChars) return text
    val prefix = text.substring(0, maxChars)
    var math: OpenMath? = null
    var codeTicks = 0
    var fenceTicks = 0
    var lineStart = true
    var i = 0

    fun tickRun(at: Int): Int {
        var end = at
        while (end < prefix.length && prefix[end] == '`') end++
        return end - at
    }

    while (i < prefix.length) {
        if (prefix[i] == '\n') {
            // Inline dollar/paren math cannot cross a line; display math can.
            if (math?.delimiter == "$" || math?.delimiter == "\\(") math = null
            lineStart = true
            i++
            continue
        }
        if (lineStart && fenceTicks == 0 && codeTicks == 0 && math == null) {
            var start = i
            while (start < prefix.length && (prefix[start] == ' ' || prefix[start] == '\t')) start++
            val ticks = tickRun(start)
            if (ticks >= 3) {
                if (fenceTicks == 0) fenceTicks = ticks else if (ticks >= fenceTicks) fenceTicks = 0
                i = start + ticks
                lineStart = false
                continue
            }
        }
        lineStart = false
        if (fenceTicks > 0) {
            i++
            continue
        }
        if (prefix[i] == '`' && math == null) {
            val ticks = tickRun(i)
            if (codeTicks == 0) codeTicks = ticks else if (codeTicks == ticks) codeTicks = 0
            i += ticks
            continue
        }
        if (codeTicks > 0) {
            i++
            continue
        }

        val open = math
        if (open != null) {
            val close = when (open.delimiter) {
                "\\(" -> "\\)"
                "\\[" -> "\\]"
                else -> open.delimiter
            }
            if (prefix.startsWith(close, i)) {
                math = null
                i += close.length
                continue
            }
            // A backtick invalidates single-dollar math in MarkdownParser; let it open code here.
            if (open.delimiter == "$" && prefix[i] == '`') {
                math = null
                continue
            }
            if (prefix[i] == '\\' && i + 1 < prefix.length) i += 2 else i++
            continue
        }

        if (prefix[i] == '\\') {
            val next = prefix.getOrNull(i + 1)
            if (next == '(' || next == '[') {
                math = OpenMath("\\$next", i)
            }
            // Skipping the escaped character also handles \\\\$ versus \\$ correctly.
            i += if (i + 1 < prefix.length) 2 else 1
            continue
        }
        if (prefix[i] == '$') {
            val delimiter = if (prefix.startsWith("$$", i)) "$$" else "$"
            val next = prefix.getOrNull(i + delimiter.length)
            // Match the parser's price guard: $5 is not an inline formula opener.
            if (delimiter == "$" && (next?.isWhitespace() == true || next?.isDigit() == true)) {
                i++
                continue
            }
            math = OpenMath(delimiter, i)
            i += delimiter.length
            continue
        }
        i++
    }
    return math?.let { prefix.substring(0, it.start) } ?: prefix
}

/**
 * What the transcript shows of one message before the reader asks for the rest.
 *
 * [visible] is always whole Markdown blocks, cut from the original source lines: the preview
 * may stop between blocks but never inside a table, a fence or a paragraph. Cutting inside a
 * table used to leave its divider row in the prose (the unaligned "| --- | --- |" text a
 * reader saw) and cutting inside a fence used to leave an unterminated code block.
 *
 * [long] is true when anything was withheld — the "展开全文" door hangs off it, not off a
 * character count. [omitted] is the first table or code block left out, so the caller can name
 * what is missing instead of dropping it silently (see [transcriptPreviewOmission]).
 */
internal data class TranscriptPreview(
    val visible: String,
    val long: Boolean,
    val lineCount: Int,
    val omitted: MdBlock? = null,
)

/** The stand-in line for a withheld block, or null when there is nothing worth naming. */
internal fun transcriptPreviewOmission(omitted: MdBlock?): String? = when (omitted) {
    is MdBlock.Table -> "表格较长，展开全文查看"
    is MdBlock.Code -> "代码较长，展开全文查看"
    is MdBlock.Image -> "图片未显示，展开全文查看"
    else -> null
}

internal fun transcriptPreview(text: String, expanded: Boolean): TranscriptPreview {
    val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    if (expanded) return TranscriptPreview(text, lines.size > PREVIEW_LINES, lines.size)

    val spans = MarkdownParser.parseSpans(text)
    val kept = mutableListOf<MdBlockSpan>()
    val dropped = mutableListOf<MdBlockSpan>()
    // Set when the tail of a prose block had to be cut away inside the block itself.
    var cutInside = false
    // A block costs its own lines plus one blank separator; the first kept block is free of
    // one, the way the rendered column joins them.
    var used = 0
    for (span in spans) {
        val cost = span.endLine - span.startLine + if (kept.isEmpty()) 0 else 1
        if (used + cost <= PREVIEW_LINES) {
            kept += span
            used += cost
        } else dropped += span
    }
    // Never an empty preview: an opening paragraph longer than the whole budget is kept and cut
    // inside itself, which prose survives. A table or a fence gets no such cut.
    if (kept.isEmpty()) {
        spans.firstOrNull()?.let { first ->
            if (first.block !is MdBlock.Table && first.block !is MdBlock.Code && first.block !is MdBlock.Image) {
                kept += first
                // It was dropped a moment ago; it is kept now, so it is no longer withheld.
                dropped.remove(first)
                cutInside = first.endLine - first.startLine > PREVIEW_LINES
            }
        }
    }

    // Original lines, not a re-render: the preview reads exactly like the author wrote it, so a
    // table that survives the cut is still a table with its header, divider and whole rows.
    fun slice(span: MdBlockSpan) = lines.subList(span.startLine, span.endLine).joinToString("\n")
    fun joined(list: List<MdBlockSpan>) = list.joinToString("\n\n") { slice(it) }

    // Character budget also trims whole blocks, newest kept first, so a wide table is never cut
    // in half just because its cells are long.
    while (kept.size > 1 && joined(kept).length > PREVIEW_CHARS) {
        dropped.add(0, kept.removeAt(kept.lastIndex))
    }
    // The two ceilings apply in this order: lines first, characters second. A prose block kept
    // as the fallback stops at the same 12 lines every other preview stops at, and only then is
    // the character ceiling applied to those lines — the other way round it would leave half a
    // line at the end, which reads as broken text rather than as a preview.
    var backedOutOfMath = false
    var visible = if (cutInside) {
        val source = slice(kept.single())
        val lineCut = source.lines().take(PREVIEW_LINES).joinToString("\n").length
        markdownPreviewPrefix(source, lineCut).also {
            backedOutOfMath = it.length < lineCut
        }
    } else {
        joined(kept)
    }
    // Only a table or a fence is ever withheld whole instead of cut; prose can be cut anywhere,
    // except through a formula, where the shared prefix retreats to its opener.
    val overChars = visible.length > PREVIEW_CHARS
    // Images share the atomic rule with tables/fences: cutting `![alt](url)` at 1200
    // characters would turn one picture into half a URL and lose the whole image.
    val proseKept = kept.lastOrNull()?.block.let {
        it !is MdBlock.Table && it !is MdBlock.Code && it !is MdBlock.Image
    }
    if (overChars && proseKept) {
        visible = markdownPreviewPrefix(visible, PREVIEW_CHARS).also {
            backedOutOfMath = backedOutOfMath || it.length < PREVIEW_CHARS
        }
    }
    if (backedOutOfMath) visible += "…"

    val long = dropped.isNotEmpty() || overChars || cutInside
    if (!long) return TranscriptPreview(text, false, lines.size)
    return TranscriptPreview(
        visible = visible,
        long = true,
        lineCount = lines.size,
        omitted = dropped.firstOrNull {
            it.block is MdBlock.Table || it.block is MdBlock.Code || it.block is MdBlock.Image
        }?.block,
    )
}