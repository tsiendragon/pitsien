package com.sam.pidash.ui.markdown

/**
 * A deliberately small Markdown parser for the transcript.
 *
 * Scope is what pi actually emits in answers and tool output: headings, fenced
 * code, lists, quotes, tables, rules, and the inline set below. It is pure Kotlin
 * so the block/inline contract can be unit tested without Compose or Android —
 * the renderer only walks the tree.
 */
sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Image(val alt: String, val url: String) : MdBlock
    data class Code(val language: String?, val code: String) : MdBlock
    data class Bullets(val ordered: Boolean, val start: Int, val items: List<Item>) : MdBlock {
        /** `checked == null` is an ordinary bullet; true/false is a completed/open task. */
        data class Item(val depth: Int, val text: String, val checked: Boolean? = null)
    }
    data class Quote(val blocks: List<MdBlock>) : MdBlock
    data class Table(val header: List<String>, val rows: List<List<String>>, val align: List<String>) : MdBlock
    data object Rule : MdBlock

    /**
     * Display mathematics: the tex between `\[...\]` or `$$...$$`, without the delimiters.
     *
     * It is a block of its own — the parser only opens one where the delimiter starts its own
     * line (see [MarkdownParser.mathBlockAt]) — so it is centred on its own line and never
     * reflowed into prose. `tex` is kept raw: backslashes, `^`, `_` and `&` inside a formula
     * are LaTeX, not Markdown.
     */
    data class MathBlock(val tex: String) : MdBlock
}

/**
 * One top-level block together with the source lines it came from.
 *
 * `endLine` is exclusive, so `lines.subList(startLine, endLine)` is the block exactly as the
 * author wrote it — no trailing blank separator: the source between two blocks is precisely the
 * gap the parser skipped. The transcript preview uses this to clip at block boundaries: a table
 * or a fence is never cut in the middle, and a clipped preview can still be re-parsed as the
 * same blocks. Block equality stays line-free (`parse` drops the spans), so nothing else changes.
 */
data class MdBlockSpan(val block: MdBlock, val startLine: Int, val endLine: Int)

sealed interface MdInline {
    data class Text(val value: String) : MdInline
    data class Code(val value: String) : MdInline
    data class Strong(val children: List<MdInline>) : MdInline
    data class Em(val children: List<MdInline>) : MdInline
    data class Strike(val children: List<MdInline>) : MdInline
    data class Link(val children: List<MdInline>, val href: String) : MdInline
    data class Image(val alt: String, val url: String) : MdInline

    /**
     * A formula inside a paragraph. [display] is true only for `$$...$$` and `\[...\]` met in
     * running text (the block form is [MdBlock.MathBlock]); it selects KaTeX's display style.
     */
    data class Math(val tex: String, val display: Boolean = false) : MdInline
}

object MarkdownParser {
    private val HEADING = Regex("^(#{1,6})\\s+(.*)$")
    private val RULE = Regex("^ {0,3}(?:-{3,}|\\*{3,}|_{3,})$")
    private val LIST_ITEM = Regex("^(\\s*)([-*+]|(\\d{1,9})[.)])\\s+(.*)$")
    private val TABLE_DIVIDER = Regex("^\\s*\\|?\\s*:?-{1,}:?\\s*(\\|\\s*:?-{1,}:?\\s*)*\\|?\\s*$")
    private val STANDALONE_IMAGE = Regex("^!\\[([^]]*)]\\(([^)]+)\\)$")
    private val TASK_MARKER = Regex("^\\[([ xX])]\\s+(.*)$")

    /**
     * Characters a Markdown backslash really escapes.
     *
     * The list is the CommonMark punctuation set. Anything else is *not* an escape: `\sum`
     * stays `\sum`, `\epsilon` stays `\epsilon` and `\[` keeps its backslash, which is what
     * makes LaTeX survive the inline pass at all. Escaping every next character is what turned
     * `\[ H = \sum_{i<j} ... \]` into `[ Hepsilon=Jsumi<jj1+epsilonijj... ]` on screen.
     */
    private val ESCAPABLE = "\\`*_{}[]()#+-.!|>~$".toSet()

    fun parse(markdown: String): List<MdBlock> = parseSpans(markdown).map { it.block }

    /**
     * Reuse the stable prefix of a previous parse when [markdown] extends [previousText].
     *
     * Every block before the last is stable. The last one is reused only when its source proves
     * that appended text cannot change it; otherwise parsing resumes at that block's first line.
     * A non-prefix edit, or a previous parse without spans, falls back to a full parse.
     */
    fun parseIncremental(
        previousText: String,
        previousSpans: List<MdBlockSpan>,
        markdown: String,
    ): List<MdBlockSpan> {
        val old = previousText.normalizedLines()
        val new = markdown.normalizedLines()
        if (new == old) return previousSpans
        if (previousSpans.isEmpty() || !new.startsWith(old)) return parseSpans(new)

        val last = previousSpans.last()
        val oldLines = old.substring(lineStartOffset(old, last.startLine)).split('\n')
        val appended = new.substring(old.length)
        val reuseLast = lastBlockIsClosed(last, oldLines, old.endsWith('\n'), appended.startsWith('\n'))
        val reusableCount = if (reuseLast) previousSpans.size else previousSpans.lastIndex
        val tailStartLine = if (reuseLast) last.endLine else last.startLine
        val tailStart = lineStartOffset(old, tailStartLine)
        val tail = parseSpans(new.substring(tailStart))
        return ArrayList<MdBlockSpan>(reusableCount + tail.size).apply {
            for (index in 0 until reusableCount) add(previousSpans[index])
            tail.forEach { span ->
                add(span.copy(startLine = span.startLine + tailStartLine, endLine = span.endLine + tailStartLine))
            }
        }
    }

    private fun lastBlockIsClosed(
        span: MdBlockSpan,
        oldTailLines: List<String>,
        oldEndsWithNewline: Boolean,
        appendedStartsWithNewline: Boolean,
    ): Boolean {
        // Without a line boundary, a token can still grow a heading, a math closer, or a fence.
        if (!oldEndsWithNewline || !appendedStartsWithNewline) return false
        return when (span.block) {
            is MdBlock.Heading, is MdBlock.MathBlock, MdBlock.Rule -> true
            is MdBlock.Code -> oldTailLines.getOrNull(span.endLine - span.startLine - 1)
                ?.trim()?.startsWith("```") == true
            else -> {
                // A blank line already followed by a newline cannot be turned into content later.
                oldEndsWithNewline && (span.endLine - span.startLine until oldTailLines.size)
                    .any { oldTailLines[it].isBlank() }
            }
        }
    }

    private fun lineStartOffset(text: String, targetLine: Int): Int {
        if (targetLine <= 0) return 0
        var line = 0
        for (index in text.indices) {
            if (text[index] == '\n') {
                line++
                if (line == targetLine) return index + 1
            }
        }
        return text.length
    }

    private fun String.normalizedLines(): String = replace("\r\n", "\n").replace('\r', '\n')

    /** The same blocks as [parse], each with the source lines it occupies. */
    fun parseSpans(markdown: String): List<MdBlockSpan> {
        val lines = markdown.normalizedLines().split('\n')
        val out = mutableListOf<MdBlockSpan>()
        var i = 0
        while (i < lines.size) {
            val start = i
            val raw = lines[i]
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                i++
                continue
            }
            val block: MdBlock = when {
                trimmed.startsWith("```") -> {
                    val language = trimmed.removePrefix("```").trim().takeIf { it.isNotEmpty() }
                    val body = StringBuilder()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith("```")) {
                        body.append(lines[i]).append('\n')
                        i++
                    }
                    // The closing fence belongs to the block: a kept fence is a closed fence.
                    if (i < lines.size) i++
                    MdBlock.Code(language, body.toString().trimEnd('\n'))
                }
                HEADING.matches(trimmed) -> {
                    val match = HEADING.matchEntire(trimmed)!!
                    i++
                    MdBlock.Heading(match.groupValues[1].length, match.groupValues[2].trim())
                }
                RULE.matches(trimmed) -> {
                    i++
                    MdBlock.Rule
                }
                // `![图](/tmp/a.png)` on its own line is a block, while the same token next
                // to prose stays inline. Otherwise a one-image paragraph would never reach
                // the full-width image renderer, and prose beside an image would disappear.
                STANDALONE_IMAGE.matches(trimmed) -> {
                    val match = STANDALONE_IMAGE.matchEntire(trimmed)!!
                    i++
                    MdBlock.Image(match.groupValues[1], match.groupValues[2].trim())
                }
                // Display math owns whole lines: `\[ … \]` and `$$ … $$` may span several of
                // them, so it is claimed before the paragraph branch below would fold them
                // into running text.
                mathBlockAt(lines, i) != null -> {
                    val (block, end) = mathBlockAt(lines, i)!!
                    i = end
                    block
                }
                trimmed.startsWith(">") -> {
                    val quoted = mutableListOf<String>()
                    while (i < lines.size && lines[i].trim().startsWith(">")) {
                        quoted += lines[i].trim().removePrefix(">").removePrefix(" ").trimEnd()
                        i++
                    }
                    MdBlock.Quote(parse(quoted.joinToString("\n")))
                }
                isTableStart(lines, i) -> {
                    val header = splitRow(lines[i])
                    // Every row is normalized to the header's width: a short row gets empty
                    // cells, a long one drops the extra cells. The renderer then has one
                    // rectangular grid and cannot draw a row that is out of step.
                    val markers = splitRow(lines[i + 1])
                    val align = List(header.size) { column ->
                        val marker = markers.getOrNull(column).orEmpty()
                        when {
                            marker.startsWith(":") && marker.endsWith(":") -> "center"
                            marker.endsWith(":") -> "end"
                            else -> "start"
                        }
                    }
                    i += 2
                    val rows = mutableListOf<List<String>>()
                    while (i < lines.size && lines[i].contains('|') && lines[i].isNotBlank()) {
                        val cells = splitRow(lines[i])
                        rows += List(header.size) { column -> cells.getOrNull(column).orEmpty() }
                        i++
                    }
                    MdBlock.Table(header, rows, align)
                }
                LIST_ITEM.matches(raw) -> {
                    val ordered = LIST_ITEM.matchEntire(raw)!!.groupValues[2].first().isDigit()
                    val start = LIST_ITEM.matchEntire(raw)!!.groupValues[3].toIntOrNull() ?: 1
                    val items = mutableListOf<MdBlock.Bullets.Item>()
                    while (i < lines.size) {
                        val match = LIST_ITEM.matchEntire(lines[i]) ?: break
                        val depth = match.groupValues[1].replace("\t", "  ").length / 2
                        val body = match.groupValues[4].trim()
                        val task = TASK_MARKER.matchEntire(body)
                        // Only `[ ]`/`[x]` at the start is a task. `[x]` elsewhere is plain
                        // prose, and `[?]` must not silently turn a bullet into a checkbox.
                        val item = if (task == null) {
                            MdBlock.Bullets.Item(depth, body)
                        } else {
                            MdBlock.Bullets.Item(depth, task.groupValues[2], task.groupValues[1] != " ")
                        }
                        items += item
                        i++
                        // continuation lines belong to the previous item
                        while (i < lines.size && lines[i].isNotBlank() && !LIST_ITEM.matches(lines[i]) &&
                            !startsOtherBlock(lines, i)) {
                            val last = items.removeAt(items.lastIndex)
                            items += last.copy(text = last.text + " " + lines[i].trim())
                            i++
                        }
                    }
                    MdBlock.Bullets(ordered, start, items)
                }
                else -> {
                    val paragraph = mutableListOf<String>()
                    while (i < lines.size && lines[i].isNotBlank() && !startsOtherBlock(lines, i)) {
                        paragraph += lines[i].trim()
                        i++
                    }
                    MdBlock.Paragraph(paragraph.joinToString("\n"))
                }
            }
            out += MdBlockSpan(block, start, i)
        }
        return out
    }

    private fun startsOtherBlock(lines: List<String>, index: Int): Boolean {
        val line = lines[index]
        val trimmed = line.trim()
        if (trimmed.startsWith("```") || trimmed.startsWith(">")) return true
        if (HEADING.matches(trimmed) || RULE.matches(trimmed)) return true
        if (LIST_ITEM.matches(line) || STANDALONE_IMAGE.matches(trimmed)) return true
        // A display formula may not be swallowed by the paragraph above it either.
        if (mathBlockAt(lines, index) != null) return true
        return isTableStart(lines, index)
    }

    /**
     * A display formula starting on [start], or null when the line does not open one.
     *
     * The rule is deliberately narrow, because the cost of guessing is visible: only a line
     * whose trimmed text *begins* with `\[` or `$$` may open a block, the closer must be the
     * last thing on its line, and the tex in between may not be blank. Everything else — an
     * unmatched opener, a formula sharing a line with prose — falls back to literal text, which
     * is the conservative reading: a reader sees `\[x\]`, not an empty hole where a paragraph
     * used to be.
     *
     * Returns the block together with the exclusive end line, so `lines.subList(start, end)` is
     * still exactly the source of this block.
     */
    internal fun mathBlockAt(lines: List<String>, start: Int): Pair<MdBlock.MathBlock, Int>? {
        if (start >= lines.size) return null
        val head = lines[start].trim()
        val (open, close) = when {
            head.startsWith("\\[") -> "\\[" to "\\]"
            head.startsWith("$$") -> "$$" to "$$"
            else -> return null
        }
        fun finish(tex: String, end: Int): Pair<MdBlock.MathBlock, Int>? =
            if (tex.isBlank()) null else MdBlock.MathBlock(tex.trim()) to end

        val first = head.removePrefix(open)
        // Single-line form: `\[ x \]` with nothing after the closer.
        val sameLine = first.indexOf(close)
        if (sameLine >= 0) {
            if (first.substring(sameLine + close.length).isNotBlank()) return null
            return finish(first.substring(0, sameLine), start + 1)
        }
        val body = mutableListOf(first)
        var i = start + 1
        while (i < lines.size) {
            val line = lines[i]
            val at = line.indexOf(close)
            if (at >= 0) {
                // Trailing prose after the closer means this was not a display formula after
                // all: leaving it unclaimed lets the inline pass render it as text.
                if (line.substring(at + close.length).isNotBlank()) return null
                body += line.substring(0, at)
                return finish(body.joinToString("\n"), i + 1)
            }
            body += line
            i++
        }
        // Unclosed: literal text wins over swallowing the rest of the message.
        return null
    }

    private fun isTableStart(lines: List<String>, index: Int): Boolean {
        if (index + 1 >= lines.size) return false
        val head = lines[index]
        val divider = lines[index + 1]
        return head.contains('|') && divider.contains('-') && divider.contains('|') && TABLE_DIVIDER.matches(divider)
    }

    /**
     * One table row split into raw cell text.
     *
     * A `|` is only a separator when it is outside a code span and not escaped: cells like
     * `` `a|b` `` (an inline command) and `--flag\|other` stay in one piece instead of being
     * torn into two columns and shifting the whole row.
     *
     * The border pipes are borders, not columns: the leading row of `|| a | b ||` is the same
     * two columns as `| a | b |`, and `|` on its own is one empty cell. The trimming happens
     * after the scan, on the cell list: an empty cell between two pipes stays (it is a real
     * empty column), only the holes opened by the closing border are dropped.
     */
    internal fun splitRow(line: String): List<String> {
        val row = line.trim()
        val cells = mutableListOf<String>()
        val cell = StringBuilder()
        var i = 0
        var codeFence = 0
        while (i < row.length) {
            val ch = row[i]
            when {
                ch == '\\' && i + 1 < row.length && row[i + 1] == '|' -> {
                    cell.append('|')
                    i += 2
                }
                ch == '`' -> {
                    val run = row.substring(i).takeWhile { it == '`' }.length
                    if (codeFence == 0) codeFence = run else if (codeFence == run) codeFence = 0
                    repeat(run) { cell.append('`') }
                    i += run
                }
                ch == '|' && codeFence == 0 -> {
                    cells += cell.toString().trim()
                    cell.setLength(0)
                    i++
                }
                else -> {
                    cell.append(ch)
                    i++
                }
            }
        }
        cells += cell.toString().trim()
        // Border pipes are borders, not columns. A *run* of them is still one border per side
        // (`|| a | b ||` is the same two columns as `| a | b |`), so as many leading/trailing
        // empty cells as there were consecutive pipes are dropped — but no more: in `| | b |`
        // the first cell really is an empty column, because the pipes are not adjacent.
        // A row that is nothing but pipes collapses to a single empty cell instead of nothing.
        val leadingPipes = row.takeWhile { it == '|' }.length
        val trailingPipes = row.takeLastWhile { it == '|' }.length
        repeat(leadingPipes) { if (cells.size > 1 && cells.first().isEmpty()) cells.removeAt(0) }
        repeat(trailingPipes) { if (cells.size > 1 && cells.last().isEmpty()) cells.removeAt(cells.lastIndex) }
        return cells
    }

    /**
     * Inline parsing with the small superset the answers use. Backticks win over
     * everything else so `**not bold**` inside code stays literal.
     */
    fun inline(text: String): List<MdInline> {
        val out = mutableListOf<MdInline>()
        val plain = StringBuilder()
        var i = 0
        fun flush() {
            if (plain.isNotEmpty()) { out += MdInline.Text(plain.toString()); plain.setLength(0) }
        }
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\\' && i + 1 < text.length) {
                val next = text[i + 1]
                // `\( … \)` and `\[ … \]` are formulas, not escapes: they are checked before
                // the escape rule, because `[` on its own *is* escapable.
                if (next == '(' || next == '[') {
                    val close = if (next == '(') "\\)" else "\\]"
                    val end = text.indexOf(close, i + 2)
                    val tex = if (end > i + 2) text.substring(i + 2, end) else ""
                    // Inline math never spans a line; a display formula in running text may.
                    val spansLine = tex.contains('\n')
                    if (end > i + 2 && tex.isNotBlank() && (next == '[' || !spansLine)) {
                        flush()
                        out += MdInline.Math(tex.trim(), display = next == '[')
                        i = end + close.length
                        continue
                    }
                    // Unpaired: both characters stay visible instead of eating the paragraph.
                    plain.append('\\').append(next)
                    i += 2
                    continue
                }
                if (next in ESCAPABLE) { plain.append(next); i += 2; continue }
                // Not an escape: keep the backslash and let the next character be read normally,
                // so `\sum` stays `\sum` and `\frac{1}{2}` keeps its braces as LaTeX braces.
                plain.append('\\')
                i++
                continue
            }
            if (ch == '$') {
                val dollars = if (text.startsWith("$$", i)) "$$" else "$"
                val end = mathDollarClose(text, i + dollars.length, dollars)
                if (end > 0) {
                    flush()
                    out += MdInline.Math(text.substring(i + dollars.length, end).trim(), display = dollars == "$$")
                    i = end + dollars.length
                    continue
                }
                // `\$` is a literal dollar; an unmatched `$` is just a dollar sign.
                plain.append(dollars)
                i += dollars.length
                continue
            }
            if (ch == '`') {
                val close = text.indexOf('`', i + 1)
                if (close > i + 1) { flush(); out += MdInline.Code(text.substring(i + 1, close)); i = close + 1; continue }
            }
            if (text.startsWith("**", i) || text.startsWith("__", i)) {
                val marker = text.substring(i, i + 2)
                val close = text.indexOf(marker, i + 2)
                if (close > i + 2) {
                    flush(); out += MdInline.Strong(inline(text.substring(i + 2, close))); i = close + 2; continue
                }
            }
            if (text.startsWith("~~", i)) {
                val close = text.indexOf("~~", i + 2)
                if (close > i + 2) { flush(); out += MdInline.Strike(inline(text.substring(i + 2, close))); i = close + 2; continue }
            }
            if (ch == '*' || ch == '_') {
                val close = text.indexOf(ch, i + 1)
                if (close > i + 1) { flush(); out += MdInline.Em(inline(text.substring(i + 1, close))); i = close + 1; continue }
            }
            if (text.startsWith("![", i)) {
                val mid = text.indexOf("](", i + 2)
                val end = if (mid >= i + 2) text.indexOf(')', mid + 2) else -1
                if (mid >= i + 2 && end > mid) {
                    flush()
                    // Alt is deliberately not inline-parsed: `![*图*](a.png)` describes an
                    // image, it is not an emphasis span hiding inside another inline node.
                    out += MdInline.Image(text.substring(i + 2, mid), text.substring(mid + 2, end).trim())
                    i = end + 1
                    continue
                }
            }
            if (ch == '[') {
                val mid = text.indexOf("](", i + 1)
                val end = if (mid > 0) text.indexOf(')', mid + 2) else -1
                if (mid > 0 && end > mid) {
                    flush()
                    out += MdInline.Link(inline(text.substring(i + 1, mid)), text.substring(mid + 2, end).trim())
                    i = end + 1
                    continue
                }
            }
            plain.append(ch)
            i++
        }
        flush()
        return out
    }

    /**
     * Index of the closing `$`/`$$` for a formula opened just before [from], or -1.
     *
     * The guards are what keep prices out of the maths: an opener may not be followed by space
     * or a digit, a closer may not be preceded by space nor followed by a digit, and inline
     * (`$`) formulas may not cross a line. `价格 $5 和 $6` therefore stays prose on both sides
     * instead of turning “5 和 ” into a formula.
     */
    private fun mathDollarClose(text: String, from: Int, delimiter: String): Int {
        if (delimiter == "$$") {
            var at = text.indexOf("$$", from)
            while (at >= 0) {
                val tex = text.substring(from, at)
                if (tex.isNotBlank() && !tex.contains('\n')) return at
                at = text.indexOf("$$", at + 2)
            }
            return -1
        }
        val first = text.getOrNull(from) ?: return -1
        if (first.isWhitespace() || first.isDigit()) return -1
        var j = from
        while (j < text.length) {
            val ch = text[j]
            when {
                ch == '\n' -> return -1
                ch == '\\' -> j += 2
                // A code span is inline code, not maths: `$a`b$` is prose.
                ch == '`' -> return -1
                ch == '$' -> {
                    val before = text[j - 1]
                    val after = text.getOrNull(j + 1)
                    if (before.isWhitespace()) return -1
                    // `$5 和 $6`: a closer followed by a digit is the next price, not a closer.
                    if (after != null && after.isDigit()) return -1
                    return j
                }
                else -> j++
            }
        }
        return -1
    }
}