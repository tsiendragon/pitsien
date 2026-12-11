package com.sam.pidash.ui.markdown

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Incremental parsing must be observationally identical to parsing each whole prefix. */
class MarkdownIncrementalTest {

    private val documents = listOf(
        "第一行继续\n第二行\n\n新的段落 **加粗**\n\n# 标题\n",
        "- one\n  continuation\n- two\n\n3. third\n4. fourth\n",
        "```kotlin\nval a = 1\nval b = 2\n```\n\n```\nunclosed fence\n",
        "| 名称 | 说明 |\n| :--- | ---: |\n| a | b |\n| longer | `x|y` |\n\nafter\n",
        "\\[\nH = \\sum_{i<j} x_i\n\\]\n\n$$\ny = mx + b\n$$\n\ninline ${'$'}x${'$'} text\n",
        "# 会话\n\n说明段落\n\n> quoted **bold**\n> more\n\n| a | b |\n| --- | --- |\n| 1 | 2 |\n\n```python\nprint(1)\n```\n\n\\[\nx = 1\n\\]\n\n---\n",
        "| a | b |\n| --- | --- |\n| short |\n| 1 | 2 | 3 |\n",
        "上文\n\\[\nunclosed display math\n\n下文\n",
        "> quote\n> continuation\n\nplain\r\nwindows\r\n",
    )

    @Test
    fun everyCharacterPrefixEqualsAFullParse() {
        documents.forEach { document ->
            var previousText = ""
            var previousSpans = emptyList<MdBlockSpan>()
            document.indices.forEach { end ->
                val prefix = document.substring(0, end + 1)
                val actual = MarkdownParser.parseIncremental(previousText, previousSpans, prefix)
                assertSpans(document, prefix, actual)
                previousText = prefix
                previousSpans = actual
            }
        }
    }

    @Test
    fun closedBlocksAreTheSameInstancesOnPrefixExtension() {
        val initial = "# title\n\nstable paragraph\n\n- one\n- two\n\n```kotlin\nval x = 1\n```\n\ngrowing"
        val previous = MarkdownParser.parseSpans(initial)
        val actual = MarkdownParser.parseIncremental(initial, previous, initial + " text\n\nnext")
        assertEquals(MarkdownParser.parseSpans(initial + " text\n\nnext"), actual)
        previous.dropLast(1).forEachIndexed { index, span ->
            assertSame("closed block $index must be reused", span, actual[index])
        }
    }

    @Test
    fun nonPrefixEditsAndMissingHistoryFallBackWithoutChangingResults() {
        val previous = MarkdownParser.parseSpans("one\n\ntwo")
        assertEquals(MarkdownParser.parseSpans("one changed\n\ntwo"),
            MarkdownParser.parseIncremental("one\n\ntwo", previous, "one changed\n\ntwo"))
        assertEquals(MarkdownParser.parseSpans("fresh"),
            MarkdownParser.parseIncremental("unrelated", emptyList(), "fresh"))
    }

    private fun assertSpans(document: String, prefix: String, actual: List<MdBlockSpan>) {
        val expected = MarkdownParser.parseSpans(prefix)
        assertEquals("prefix ${prefix.length} of $document", expected.map { it.block }, actual.map { it.block })
        assertEquals("source coordinates at prefix ${prefix.length}", expected, actual)
    }
}

/** The table cache measures each distinct cell/style once, not once per table recomposition. */
class MarkdownTableMeasurementTest {
    @Test
    fun appendingRowsDoesNotRemeasureExistingCells() {
        var calls = 0
        val measurements = TableMeasurements(
            CellWidthMeasurer { text, _ -> calls++; text.length * 10 },
            Density(1f),
        )
        val regular = TextStyle()
        val bold = TextStyle()
        var table = MdBlock.Table(listOf("a", "b"), emptyList(), listOf("start", "start"))

        measureColumns(table, regular, bold, measurements)
        val initialCalls = calls
        repeat(20) { row ->
            table = table.copy(rows = table.rows + listOf(listOf("cell $row", "value $row")))
            measureColumns(table, regular, bold, measurements)
        }

        assertEquals("only the two newly appended cells are measured per row", initialCalls + 40, calls)
        assertTrue("a second pass over an unchanged table measures nothing", calls > initialCalls)
        val before = calls
        measureColumns(table, regular, bold, measurements)
        assertEquals(before, calls)
    }

    @Test
    fun headerAndBodyStylesHaveIndependentMeasurements() {
        var calls = 0
        val measurements = TableMeasurements(CellWidthMeasurer { _, _ -> calls++; 42 }, Density(1f))
        val table = MdBlock.Table(listOf("same"), listOf(listOf("same")), listOf("start"))
        measureColumns(table, TextStyle(), TextStyle(fontWeight = FontWeight.SemiBold), measurements)
        assertEquals(2, calls)
    }
}
