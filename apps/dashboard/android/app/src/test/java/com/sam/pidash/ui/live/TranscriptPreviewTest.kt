package com.sam.pidash.ui.live

import org.junit.Assert.*
import org.junit.Test

class TranscriptPreviewTest {
    @Test fun expandedLongMessageIncludesItsEnding() {
        val text = (1..70).joinToString("\n") { "Line $it" } + "\nFINAL SENTINEL"
        val result = transcriptPreview(text, expanded = true)
        assertTrue(result.long)
        assertEquals(text, result.visible)
        assertTrue(result.visible.endsWith("FINAL SENTINEL"))
    }

    @Test fun collapsedLongMessageIsStillAvailableByExpanding() {
        val text = (1..15).joinToString("\n") { "Line $it" }
        val result = transcriptPreview(text, expanded = false)
        assertTrue(result.long)
        assertEquals(15, result.lineCount)
        assertEquals(12, result.visible.lines().size)
        assertEquals(text, transcriptPreview(text, expanded = true).visible)
    }

    @Test fun longSingleLineAndShortMessagesAreHandled() {
        val longLine = "x".repeat(1250)
        assertEquals(1200, transcriptPreview(longLine, expanded = false).visible.length)
        assertEquals(longLine, transcriptPreview(longLine, expanded = true).visible)
        assertFalse(transcriptPreview("short", expanded = false).long)
    }

    @Test fun characterCutRetreatsBeforeAnOpenDollarFormula() {
        val text = "before " + "x".repeat(1190) + " \$a+b\$ after"
        val result = transcriptPreview(text, expanded = false)
        assertTrue(result.long)
        assertTrue(result.visible.endsWith("…"))
        assertFalse(result.visible.contains("\$a"))
        assertEquals(text, transcriptPreview(text, expanded = true).visible)
    }

    @Test fun characterCutRetreatsBeforeAnOpenParenFormula() {
        val text = "before " + "x".repeat(1190) + " \\(a+b\\) after"
        val result = transcriptPreview(text, expanded = false)
        assertTrue(result.long)
        assertTrue(result.visible.endsWith("…"))
        assertFalse(result.visible.contains("\\("))
    }

    @Test fun lineCutAlsoRetreatsBeforeAnOpenFormula() {
        val text = (1..11).joinToString("\n") { "Line $it" } +
            "\n说明 \\[\na+b\n\\]\nlast line"
        val result = transcriptPreview(text, expanded = false)
        assertTrue(result.long)
        assertFalse(result.visible.contains("\\["))
        assertTrue(result.visible.endsWith("…"))
    }

    @Test fun closedDollarAndDisplayFormulasSurviveThePreview() {
        val dollars = "\$x^2\$ and \$\$y^2\$\$"
        val brackets = "\\(a+b\\) and \\[c+d\\]"
        assertFalse(transcriptPreview(dollars, expanded = false).long)
        assertEquals(dollars, transcriptPreview(dollars, expanded = false).visible)
        assertFalse(transcriptPreview(brackets, expanded = false).long)
        assertEquals(brackets, transcriptPreview(brackets, expanded = false).visible)
    }

    @Test fun escapedDollarsAndDollarsInsideCodeDoNotOpenMath() {
        val inline = "\\" + "\$price `" + "\$not_math\$` " + "x".repeat(1250)
        val inlineResult = transcriptPreview(inline, expanded = false)
        assertEquals(1200, inlineResult.visible.length)
        assertTrue(inlineResult.visible.contains("\$not_math\$"))

        val fenced = "prefix\n```text\n\$also_not_math\$\n```\n" + "x".repeat(1250)
        val fencedResult = transcriptPreview(fenced, expanded = false)
        assertTrue(fencedResult.visible.contains("\$also_not_math\$"))
        assertTrue(fencedResult.long)

        val directFence = "```\n\$unclosed_in_code\n```\n" + "x".repeat(30)
        assertEquals(directFence.take(35), markdownPreviewPrefix(directFence, 35))
    }

    @Test fun plainPrefixTruncationAndCompleteInputAreUnchanged() {
        val plain = "x".repeat(1250)
        assertEquals(plain.take(1200), markdownPreviewPrefix(plain, 1200))
        assertEquals("short", markdownPreviewPrefix("short", 5))
        assertEquals("", markdownPreviewPrefix("anything", 0))
    }

    @Test fun sharedPrefixRetreatsFromAllFourMathDelimiters() {
        listOf("\$a+b\$", "\$\$a+b\$\$", "\\(a+b\\)", "\\[a+b\\]").forEach { formula ->
            val text = "keep$formula after"
            assertEquals("keep", markdownPreviewPrefix(text, text.indexOf(formula) + 4))
        }
    }
}
