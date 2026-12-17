package com.sam.pidash.ui.markdown

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.ui.theme.PiDashTheme
import com.sam.pidash.ui.theme.PiType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Measures real CJK line geometry; no source-level assertion stands in for justification. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class MarkdownJustifyTest {
    @get:Rule val compose = createComposeRule()

    private fun render(markdown: String) {
        compose.setContent {
            PiDashTheme {
                Surface(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        MarkdownBody(markdown)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun assertJustified(label: String, layout: TextLayoutResult) {
        val measurements = (0 until layout.lineCount - 1).map { line ->
            val right = layout.getLineRight(line)
            Triple(line, right, layout.size.width - right)
        }
        println("MarkdownJustify $label: width=${layout.size.width}px, lines=${layout.lineCount}, " +
            "nonFinal=$measurements, finalRight=${layout.getLineRight(layout.lineCount - 1)}")
        assertTrue("$label 探针需要至少两行，实际 ${layout.lineCount}", layout.lineCount >= 2)
        assertEquals(TextAlign.Justify, layout.layoutInput.style.textAlign)
        assertTrue(layout.layoutInput.softWrap)
        measurements.forEach { (line, right, difference) ->
            assertTrue(
                "$label 第 $line 行未两端对齐：right=$right, width=${layout.size.width}, difference=$difference",
                kotlin.math.abs(difference) < 2f,
            )
        }
    }

    @Test
    fun latinSpacesJustifyInTheSameRobolectricPipeline() {
        val paragraph = "Justify stretches ordinary word spaces on every non final line " +
            "so the measured right edge reaches the full reading column width. " +
            "Additional words make this a reliable multiline layout probe for Robolectric."
        var layout: TextLayoutResult? = null
        compose.setContent {
            PiDashTheme {
                Surface(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(paragraph, modifier = Modifier.fillMaxWidth(),
                            style = TextStyle(textAlign = TextAlign.Justify),
                            onTextLayout = { layout = it })
                    }
                }
            }
        }
        compose.waitForIdle()
        val result = layout!!
        println("MarkdownJustify Latin control: width=${result.size.width}px, lines=${result.lineCount}, " +
            "rights=${(0 until result.lineCount).map(result::getLineRight)}")
        assertTrue(result.lineCount >= 2)
        (0 until result.lineCount - 1).forEach { line ->
            assertTrue(kotlin.math.abs(result.size.width - result.getLineRight(line)) < 2f)
        }
    }

    @Test
    fun chineseWithWordSpacesJustifiesThroughMarkdownBody() {
        val paragraph = "两端对齐 让中文正文 的右边缘 保持整齐 同时保留 行内代码 和链接样式 " +
            "这一段文字 会在手机 阅读栏中 自动换行 非末行应该 延伸到 布局的 右边界 " +
            "继续补充 真实正文 确保测试 测量的是 多行排版 而不是 单行宽度"
        render(paragraph)
        assertJustified("CJK with word spaces",
            compose.onNodeWithText(paragraph, substring = true).textLayoutResult())
    }

    @Test
    fun continuousChineseJustifiesWithoutChangingTheFinalLine() {
        val paragraph = "两端对齐让中文正文的右边缘保持整齐，同时保留行内代码和链接样式。" +
            "这一段文字会在手机阅读栏中自动换行，非末行应该延伸到布局的右边界。" +
            "继续补充真实正文，确保测试测量的是多行排版而不是单行宽度。"
        render(paragraph)
        val layout = compose.onNodeWithText(paragraph, substring = true).textLayoutResult()
        assertJustified("continuous CJK", layout)
        assertEquals(paragraph, layout.layoutInput.text.text)
        assertTrue("末行不应被人为拉满", layout.size.width - layout.getLineRight(layout.lineCount - 1) > 24f)
    }

    @Test
    fun chineseWithInlineCodeJustifiesWithoutStretchingOrSplittingCode() {
        val paragraph = "检查会话前先执行 `adb reverse` 配置端口，再阅读返回结果并确认连接状态。" +
            "需要用户确认时保留 `confirm` 命令的行内代码样式，后续中文正文继续自然换行，" +
            "所有非末行都应该对齐，而命令本身的字符宽度不随正文空隙变化。"
        render(paragraph)
        val layout = compose.onNodeWithText("检查会话前先执行", substring = true).textLayoutResult()
        assertJustified("CJK with inline code", layout)

        val text = layout.layoutInput.text
        val codeRanges = text.spanStyles.filter { it.item.fontFamily == PiType.codeFamily }
        assertEquals(2, codeRanges.size)
        codeRanges.forEach { code ->
            assertTrue("代码 token 必须保持单行：$code",
                layout.getLineForOffset(code.start) == layout.getLineForOffset(code.end - 1))
            assertFalse("代码自身样式不应有字距：$code", code.item.letterSpacing.isSpecified)
            val stretched = text.spanStyles.filter { span ->
                span.item.letterSpacing.isSpecified && span.start < code.end && span.end > code.start
            }
            assertTrue("代码区间不得叠加字距 span：$stretched", stretched.isEmpty())
            println("MarkdownJustify code token '${text.text.substring(code.start, code.end)}': " +
                "range=${code.start}..${code.end}, line=${layout.getLineForOffset(code.start)}, " +
                "width=${layout.getBoundingBox(code.end - 1).right - layout.getBoundingBox(code.start).left}px")
        }
    }

    @Test
    fun quotesAndListItemsUseTheSameCjkJustification() {
        val quote = "引用中的连续中文正文也应该在自动换行之后保持右边缘整齐，" +
            "这里继续补充足够的文字，让它在真实阅读栏中形成多行，同时保留引用样式。"
        val item = "列表项中的连续中文正文同样需要在非末行分配剩余空隙，" +
            "这段文字用于验证递归列表渲染，而不是只验证普通的顶层段落。"
        render("> $quote\n\n- $item")
        assertJustified("quote", compose.onNodeWithText(quote).textLayoutResult())
        assertJustified("list item", compose.onNodeWithText(item).textLayoutResult())
    }

    @Test
    fun singleLineParagraphKeepsItsNaturalAdvanceAndHasNoJustificationSpans() {
        val paragraph = "短小中文段落保持原样。"
        render(paragraph)
        val layout = compose.onNodeWithText(paragraph).textLayoutResult()
        assertEquals(1, layout.lineCount)
        assertEquals(paragraph, layout.layoutInput.text.text)
        assertTrue(layout.layoutInput.text.spanStyles.none { it.item.letterSpacing.isSpecified })
        println("MarkdownJustify single line: width=${layout.size.width}px, right=${layout.getLineRight(0)}, " +
            "spans=${layout.layoutInput.text.spanStyles}")
    }
}
