package com.sam.pidash.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two bugs from the screenshot, asserted where they live: in the parser.
 *
 * The first is the escaping rule — a backslash may only swallow the characters Markdown really
 * escapes, otherwise `\sum`, `\epsilon`, `\frac` and `\[` lose their backslashes and the formula
 * arrives as `[ Hepsilon=Jsumi<jj1+epsilonijj… ]`. The second is the delimiter set: `\[…\]`,
 * `$$…$$`, `\(…\)` and `$…$`, with the conservative boundaries that keep `价格 $5 和 $6` prose and
 * unmatched delimiters literal.
 *
 * The formula under test is the one from the screenshot, verbatim.
 */
class MarkdownMathTest {

    /** Exactly what the model wrote, backslashes and all. */
    private val screenshotTex =
        """H = \sum_{i<j}(1+\epsilon_{ij}), \mathbf{s}_i\cdot\mathbf{s}_j, \qquad \sum_{i<j}|\epsilon_{ij}|\le 10^{-3}."""

    private fun texts(inlines: List<MdInline>): String = inlines.joinToString("") { node ->
        when (node) {
            is MdInline.Text -> node.value
            is MdInline.Code -> "`${node.value}`"
            is MdInline.Math -> node.tex
            is MdInline.Strong -> texts(node.children)
            is MdInline.Em -> texts(node.children)
            is MdInline.Strike -> texts(node.children)
            is MdInline.Link -> texts(node.children)
            is MdInline.Image -> node.alt
        }
    }

    /* ------------------------------------------------------------------ bug 1: escapes */

    @Test
    fun latexCommandsKeepTheirBackslashThroughTheInlinePass() {
        val parsed = MarkdownParser.inline("""a \sum_{i<j} \frac{1}{2} \epsilon \cdot b""")
        assertEquals("""a \sum_{i<j} \frac{1}{2} \epsilon \cdot b""", texts(parsed))
    }

    @Test
    fun onlyTheMarkdownEscapableCharactersAreEscaped() {
        // `\*` really is an escaped asterisk: no emphasis, the asterisk stays.
        assertEquals("a *not em* b", texts(MarkdownParser.inline("""a \*not em\* b""")))
        // `\s`, `\e`, `\f` and `\` + digit are not escapes at all.
        assertEquals("""\s \e \f \1""", texts(MarkdownParser.inline("""\s \e \f \1""")))
        // A trailing lone backslash must survive too, not crash the scanner.
        assertEquals("""x \""", texts(MarkdownParser.inline("""x \""")))
    }

    /* ------------------------------------------------------------------ bug 2: delimiters */

    @Test
    fun bracketedDisplayMathIsABlockAndKeepsTheTex() {
        val markdown = "\\[$screenshotTex\\]"
        val block = MarkdownParser.parse(markdown).single() as MdBlock.MathBlock
        assertEquals(screenshotTex, block.tex)
        // The exact damage the screenshot showed must not be in there any more.
        assertFalse(block.tex.contains("Hepsilon"))
        assertTrue(block.tex.contains("\\epsilon_{ij}"))
        assertTrue(block.tex.contains("\\sum_{i<j}"))
        assertTrue(block.tex.contains("\\mathbf{s}_i"))
    }

    @Test
    fun bracketedDisplayMathMaySpanLines() {
        val markdown = "\\[\n  E = mc^2 \\\\\n  m = \\frac{E}{c^2}\n\\]"
        val block = MarkdownParser.parse(markdown).single() as MdBlock.MathBlock
        assertTrue(block.tex.contains("E = mc^2"))
        assertTrue(block.tex.contains("\\frac{E}{c^2}"))
        assertTrue(block.tex.contains("\n"))
    }

    @Test
    fun dollarDisplayMathIsABlockToo() {
        val block = MarkdownParser.parse("$$\nx^2 + y^2 = z^2\n$$").single() as MdBlock.MathBlock
        assertEquals("x^2 + y^2 = z^2", block.tex)
        assertEquals("a+b", (MarkdownParser.parse("${'$'}${'$'}a+b${'$'}${'$'}").single() as MdBlock.MathBlock).tex)
    }

    @Test
    fun inlineDollarAndParenMathStayInTheParagraph() {
        val dollar = MarkdownParser.inline("设 \$x^2\$ 为面积")
        assertEquals(listOf("text", "math", "text"), dollar.map {
            when (it) {
                is MdInline.Text -> "text"
                is MdInline.Math -> "math"
                else -> "other"
            }
        })
        assertEquals("x^2", dollar.filterIsInstance<MdInline.Math>().single().tex)
        assertFalse(dollar.filterIsInstance<MdInline.Math>().single().display)

        val paren = MarkdownParser.inline("""设 \(a_i\) 为项""")
        assertEquals("a_i", paren.filterIsInstance<MdInline.Math>().single().tex)
        assertFalse(paren.filterIsInstance<MdInline.Math>().single().display)
        assertEquals("设  为项", texts(paren).replace("a_i", ""))
    }

    @Test
    fun inlineMathDoesNotCrossALine() {
        val parsed = MarkdownParser.inline("see \\(a\nb\\) here")
        assertTrue("an unclosed inline formula stays literal", parsed.filterIsInstance<MdInline.Math>().isEmpty())
        assertTrue(texts(parsed).contains("\\(a"))
    }

    @Test
    fun escapedDollarIsALiteralDollar() {
        val parsed = MarkdownParser.inline("costs \\\$5 today")
        assertTrue(parsed.filterIsInstance<MdInline.Math>().isEmpty())
        assertEquals("costs \$5 today", texts(parsed))
    }

    @Test
    fun pricesAreNotFormulas() {
        // Both sides of the second `$` are digits, so neither delimiter opens a formula.
        val parsed = MarkdownParser.inline("价格 \$5 和 \$6 共 \$11")
        assertTrue("prices must stay prose: ${texts(parsed)}", parsed.filterIsInstance<MdInline.Math>().isEmpty())
        assertEquals("价格 \$5 和 \$6 共 \$11", texts(parsed))
    }

    @Test
    fun unpairedDelimitersStayVisible() {
        assertTrue(MarkdownParser.inline("开区间 \\[ 未闭合").filterIsInstance<MdInline.Math>().isEmpty())
        assertTrue(MarkdownParser.inline("开区间 \\[ 未闭合").joinToString("") {
            (it as? MdInline.Text)?.value ?: ""
        }.contains("\\["))
        assertTrue(MarkdownParser.inline("价格 5\$ 也算").filterIsInstance<MdInline.Math>().isEmpty())
        assertTrue("an unclosed block must not eat the message",
            MarkdownParser.parse("\\[\nunclosed text").all { it !is MdBlock.MathBlock })
    }

    @Test
    fun codeSpansAndFencesNeverContainFormulas() {
        val inline = MarkdownParser.inline("`a\$b\$c` and \$x\$")
        assertEquals("a\$b\$c", inline.filterIsInstance<MdInline.Code>().single().value)
        assertEquals("x", inline.filterIsInstance<MdInline.Math>().single().tex)
        val fenceBody = "\\[ x \\]\n" + '$' + '$' + "y" + '$'
        val fence = MarkdownParser.parse("```\n" + fenceBody + "\n```")
        val code = fence.single() as MdBlock.Code
        assertEquals("a fence is code, delimiters and all", fenceBody, code.code)
    }

    @Test
    fun mathBlockSpansReplayTheirSourceLines() {
        val markdown = "上文\n\n\\[\n  a = b\n\\]\n\n后文"
        val spans = MarkdownParser.parseSpans(markdown)
        val math = spans.single { it.block is MdBlock.MathBlock }
        assertEquals("math block starts on its own line", 2, math.startLine)
        val lines = markdown.split('\n')
        assertEquals(listOf("\\[", "  a = b", "\\]"), lines.subList(math.startLine, math.endLine))
        // Re-parsing exactly those lines gives the same block, which is what the preview relies on.
        val replay = MarkdownParser.parse(lines.subList(math.startLine, math.endLine).joinToString("\n"))
        assertEquals(math.block, replay.single())
    }

    @Test
    fun aFormulaSharingItsLineWithProseIsNotABlock() {
        // Not a display formula: `\[` must start a line, so this stays a paragraph whose inline
        // pass renders the formula in the text flow.
        val blocks = MarkdownParser.parse("说明 \\[x^2\\] 结束")
        val paragraph = blocks.single() as MdBlock.Paragraph
        assertEquals("说明 \\[x^2\\] 结束", paragraph.text)
        assertTrue(MarkdownParser.inline(paragraph.text).any { it is MdInline.Math })
    }

    @Test
    fun displayMathInterruptsAParagraphAndIsNotSwallowedByIt() {
        val blocks = MarkdownParser.parse("上文\n\\[\nx = 1\n\\]\n下文")
        assertEquals(3, blocks.size)
        assertTrue(blocks[0] is MdBlock.Paragraph)
        assertEquals(MdBlock.MathBlock("x = 1"), blocks[1])
        assertEquals(MdBlock.Paragraph("下文"), blocks[2])
    }

    @Test
    fun mathIsNotRewrittenByEmphasisOrLinks() {
        val inlines = MarkdownParser.inline("\\[a_1 + b_2\\] 与 \$x\$")
        // `_` inside the tex must not open emphasis.
        val math = inlines.filterIsInstance<MdInline.Math>()
        assertEquals("a_1 + b_2", math[0].tex)
        assertTrue(math[0].display)
        assertEquals("x", math[1].tex)
        assertTrue(inlines.none { it is MdInline.Em })
    }
}