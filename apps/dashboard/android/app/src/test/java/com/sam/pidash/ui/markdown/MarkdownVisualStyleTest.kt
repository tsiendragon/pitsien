package com.sam.pidash.ui.markdown

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.sam.pidash.ui.theme.PiDashTheme
import com.sam.pidash.ui.theme.PiType
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Markdown 阅读节奏、标题层级和轻量表格/代码样式的回归测试。 */
class MarkdownVisualStyleTest {
    private val source = File("src/main/java/com/sam/pidash/ui/markdown/MarkdownBody.kt").readText()

    @Test fun bodyAndHeadingsUseTheReadingScale() {
        assertEquals(15.sp, PiType.body.fontSize)
        assertEquals(24.sp, PiType.body.lineHeight)

        val h1 = markdownHeadingStyle(PiType.body, 1)
        assertEquals(19.5f, h1.fontSize.value, 0.001f)
        assertEquals(31.2f, h1.lineHeight.value, 0.001f)
        assertEquals(FontWeight.Bold, h1.fontWeight)

        val h2 = markdownHeadingStyle(PiType.body, 2)
        assertEquals(17.25f, h2.fontSize.value, 0.001f)
        assertEquals(FontWeight.Bold, h2.fontWeight)

        val h3 = markdownHeadingStyle(PiType.body, 3)
        assertEquals(15.75f, h3.fontSize.value, 0.001f)
        assertEquals(FontWeight.SemiBold, h3.fontWeight)
    }

    @Test fun gapsFollowAdjacentBlockTypes() {
        val heading = MdBlock.Heading(2, "标题")
        val paragraph = MdBlock.Paragraph("正文")
        val nextParagraph = MdBlock.Paragraph("下一段")
        val code = MdBlock.Code("kotlin", "val x = 1")
        val table = MdBlock.Table(listOf("列"), listOf(listOf("值")), listOf("start"))

        assertEquals(16.dp, blockGap(paragraph, heading))
        assertEquals(4.dp, blockGap(heading, paragraph))
        assertEquals(12.dp, blockGap(paragraph, nextParagraph))
        assertEquals(12.dp, blockGap(paragraph, code))
        assertEquals(12.dp, blockGap(code, paragraph))
        assertEquals(12.dp, blockGap(paragraph, table))
        assertEquals(12.dp, blockGap(table, paragraph))
        assertEquals(8.dp, blockGap(paragraph, MdBlock.Bullets(false, 1, emptyList())))
    }

    @Test fun tableHasOnlyHorizontalRulesAndOpenRows() {
        val table = source.substringAfter("private fun TableBlock").substringBefore("private fun growToFill")
        val cell = source.substringAfter("private fun TableCell").substringBefore("private fun codeColor")

        assertFalse("表头不应有灰色填充", table.contains("surfaceVariant"))
        assertFalse("单元格不应画竖线", cell.contains("drawBehind") || cell.contains("drawLine"))
        assertTrue(table.contains("HorizontalDivider(thickness = Hairline, color = scheme.outline.copy(alpha = Tints.Separator))"))
        assertTrue(table.contains("HorizontalDivider(thickness = Hairline, color = scheme.outline.copy(alpha = Tints.Hairline))"))
        assertTrue(source.contains("private val CellPadV = 10.dp"))
    }

    @Test fun codeAndInlineCodeUseLightWashes() {
        val code = source.substringAfter("private fun CodeBlock").substringBefore("private fun alignOf")
        assertTrue(code.contains("scheme.surfaceVariant.copy(alpha = Tints.Tint), Radii.card"))
        assertTrue(code.contains(".border(Hairline, scheme.outline.copy(alpha = Tints.Hairline), Radii.card)"))
        assertTrue(code.contains(".padding(horizontal = Spacing.md, vertical = 10.dp)"))
        assertTrue(source.contains("val codeBackground = MaterialTheme.colorScheme.onSurface.copy(alpha = Tints.Tint)"))
    }
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class MarkdownVisualStyleScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun render(dark: Boolean = false) {
        compose.setContent {
            PiDashTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        MarkdownBody(
                            """
                            # 阅读排版

                            正文使用舒展的行高，行内代码 `Parser` 保留轻量底色。

                            ## 表格与代码

                            > 引用保留细线，文字降低一级。

                            - 列表项一
                            - 列表项二

                            | 文件 | 状态 |
                            | :--- | ---: |
                            | MarkdownBody.kt | 完成 |
                            | Tokens.kt | 完成 |

                            ```kotlin
                            val readable = true
                            ```
                            """.trimIndent(),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun readingTypographyScreenshot() {
        render()
        compose.onRoot().captureRoboImage("src/test/screenshots/markdown-visual-style.png")
    }

    @Test fun readingTypographyDarkScreenshot() {
        render(dark = true)
        compose.onRoot().captureRoboImage("src/test/screenshots/markdown-visual-style-dark.png")
    }
}
