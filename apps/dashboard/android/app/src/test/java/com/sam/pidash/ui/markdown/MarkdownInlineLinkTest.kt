package com.sam.pidash.ui.markdown

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.ui.theme.PiDashTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Links inside `MarkdownBody`, hit where their glyphs really are.
 *
 * The renderer paints a paragraph as one `AnnotatedString`, so a link is a character range,
 * not a node: `onNodeWithText("文档")` matches the whole paragraph and its centre may sit in
 * plain prose. These tests therefore read the paragraph's real `TextLayoutResult` (through
 * Compose's own `GetTextLayoutResult` semantics action) and tap a specific character:
 * the link label opens it, the prose right next to it does not. That is the contract the
 * transcript, the content sheet and every other `MarkdownBody` caller rely on.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class MarkdownInlineLinkTest {
    @get:Rule val compose = createComposeRule()

    private fun fixture(markdown: String, onOpenUrl: (String) -> Unit = {}, onOpenPath: (String) -> Unit = {}) {
        compose.setContent {
            PiDashTheme {
                Surface(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        MarkdownBody(markdown, onOpenPath = onOpenPath, onOpenUrl = onOpenUrl)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun paragraph(text: String) = compose.onNodeWithText(text, substring = true)

    @Test
    fun tappingTheLinkLabelOpensItsUrl() {
        val opened = mutableListOf<String>()
        fixture("见 [文档](https://example.com/doc)", onOpenUrl = { opened += it })
        val layout = paragraph("见 文档").textLayoutResult()
        paragraph("见 文档").tapCharAt(layout.charIndexOf("文档"))
        compose.waitForIdle()
        assertEquals(listOf("https://example.com/doc"), opened)
    }

    @Test
    fun tappingTheProseBesideTheLinkOpensNothing() {
        val opened = mutableListOf<String>()
        fixture("见 [文档](https://example.com/doc)", onOpenUrl = { opened += it })
        val layout = paragraph("见 文档").textLayoutResult()
        // Same paragraph, same line, a real glyph in front of the label: proof the tap above
        // was aimed, not "the whole line opens whatever it can".
        paragraph("见 文档").tapCharAt(layout.charIndexOf("见"))
        compose.waitForIdle()
        assertTrue("正文里的普通字不应打开链接：$opened", opened.isEmpty())
        // And the tap still lands on the label when aimed at it after that miss.
        paragraph("见 文档").tapCharAt(layout.charIndexOf("文"))
        compose.waitForIdle()
        assertEquals(listOf("https://example.com/doc"), opened)
    }

    @Test
    fun theLastCharacterOfTheLinkIsStillInsideIt() {
        val opened = mutableListOf<String>()
        fixture("见 [文档](https://example.com/doc)", onOpenUrl = { opened += it })
        val layout = paragraph("见 文档").textLayoutResult()
        val last = layout.charIndexOf("文档") + "文档".length - 1
        paragraph("见 文档").tapCharAt(last)
        compose.waitForIdle()
        assertEquals(listOf("https://example.com/doc"), opened)
    }

    @Test
    fun aRelativeLinkInProseOpensThePathCallbackNotTheUrlOne() {
        val urls = mutableListOf<String>()
        val paths = mutableListOf<String>()
        fixture("打开 [配置](docs/config.md) 看看", onOpenUrl = { urls += it }, onOpenPath = { paths += it })
        val layout = paragraph("打开 配置").textLayoutResult()
        paragraph("打开 配置").tapCharAt(layout.charIndexOf("配置"))
        compose.waitForIdle()
        assertEquals(listOf("docs/config.md"), paths)
        assertTrue("相对链接不应走 onOpenUrl：$urls", urls.isEmpty())
    }

    @Test
    fun aBareUrlIsTappableAtItsOwnGlyphs() {
        val opened = mutableListOf<String>()
        fixture("见 https://example.com/doc 结束", onOpenUrl = { opened += it })
        val layout = paragraph("https://example.com/doc").textLayoutResult()
        paragraph("https://example.com/doc").tapCharAt(layout.charIndexOf("https://example.com/doc") + 4)
        compose.waitForIdle()
        assertEquals(listOf("https://example.com/doc"), opened)
    }

    @Test
    fun everyParagraphKeepsItsOwnLink() {
        val opened = mutableListOf<String>()
        fixture(
            "第一段 [甲](https://example.com/a)\n\n第二段 [乙](https://example.com/b)",
            onOpenUrl = { opened += it },
        )
        // Two blocks, two independent layouts: the second link is found in its own paragraph.
        val second = compose.onNode(hasText("第二段 乙")).textLayoutResult()
        compose.onNode(hasText("第二段 乙")).tapCharAt(second.charIndexOf("乙"))
        compose.waitForIdle()
        assertEquals(listOf("https://example.com/b"), opened)
    }
}