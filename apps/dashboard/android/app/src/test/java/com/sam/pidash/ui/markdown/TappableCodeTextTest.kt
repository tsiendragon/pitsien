package com.sam.pidash.ui.markdown

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.ui.theme.CodeColors
import com.sam.pidash.ui.theme.PiDashTheme
import com.sam.pidash.ui.theme.PiType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Character-accurate path/URL taps in inline and fenced code. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class TappableCodeTextTest {
    @get:Rule val compose = createComposeRule()

    private val paths = mutableListOf<String>()
    private val urls = mutableListOf<String>()
    private var pathColor = Color.Unspecified

    private fun fixture(markdown: String) {
        paths.clear()
        urls.clear()
        compose.setContent {
            PiDashTheme {
                pathColor = MaterialTheme.colorScheme.tertiary
                Surface(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        MarkdownBody(markdown, onOpenPath = { paths += it }, onOpenUrl = { urls += it })
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun body(text: String, substring: Boolean = true) = compose.onNodeWithText(text, substring = substring)

    @Test
    fun fencedAbsolutePathIsTappableButOtherCharactersAreNot() {
        val code = "val path = \"/repo/src/Main.kt\"\nval untouched = true"
        fixture("```kotlin\n$code\n```")
        compose.onNodeWithTag(MarkdownCodeBodyTag).assertExists()
        val text = body(code)
        val layout = text.textLayoutResult()

        text.tapCharAt(layout.charIndexOf("val untouched"))
        compose.runOnIdle { assertTrue(paths.isEmpty()) }
        text.tapCharAt(layout.charIndexOf("/repo/src/Main.kt") + 6)
        compose.runOnIdle { assertEquals(listOf("/repo/src/Main.kt"), paths) }
    }

    @Test
    fun fencedTokensKeepBothTappableStylingAndSyntaxHighlighting() {
        fixture("```kotlin\nval path = \"/repo/src/Main.kt\"\n```")
        val layout = body("val path").textLayoutResult()
        val annotated = layout.layoutInput.text
        val pathStart = annotated.text.indexOf("/repo/src/Main.kt")
        val valSpan = annotated.spanStyles.single { it.start == 0 && it.end == 3 }
        val pathSpans = annotated.spanStyles.filter { it.start <= pathStart && it.end >= pathStart + 5 }

        assertEquals(CodeColors.of(dark = false).keyword, valSpan.item.color)
        assertEquals(pathColor, pathSpans.first { it.item.textDecoration != null }.item.color)
        assertTrue(pathSpans.any { it.item.fontFamily == null })
        assertTrue(annotated.spanStyles.any { it.item.color == CodeColors.of(dark = false).string })
    }

    @Test
    fun fencedUrlOpensAndHorizontalScrollStillWorks() {
        val url = "https://example.com/docs"
        fixture("```bash\n$url ${"padding ".repeat(80)}\n```")
        val text = body(url)
        val layout = text.textLayoutResult()
        text.tapCharAt(layout.charIndexOf(url) + 8)
        compose.runOnIdle { assertEquals(listOf(url), urls) }

        val scroller = compose.onNodeWithTag(MarkdownCodeBodyTag)
        fun scrollOffset() = scroller.fetchSemanticsNode()
            .config[SemanticsProperties.HorizontalScrollAxisRange].value()
        val before = scrollOffset()
        scroller.performTouchInput { swipeLeft() }
        compose.waitForIdle()
        val after = scrollOffset()
        assertTrue("点击识别不应拦截横向拖动：$before -> $after", after > before + 1f)
        compose.runOnIdle { assertEquals(listOf(url), urls) }
    }

    @Test
    fun inlineCodePathIsTappableWithoutItsPaddingSpaces() {
        fixture("前 `/repo/src/Main.kt` 后")
        val text = body(" /repo/src/Main.kt ")
        val layout = text.textLayoutResult()
        val start = layout.charIndexOf(" /repo/src/Main.kt ")

        text.tapCharAt(start)
        compose.runOnIdle { assertTrue(paths.isEmpty()) }
        text.tapCharAt(start + " /repo/src/Main.kt".length)
        compose.runOnIdle { assertTrue(paths.isEmpty()) }
        text.tapCharAt(start + 5)
        compose.runOnIdle { assertEquals(listOf("/repo/src/Main.kt"), paths) }

        val annotated = layout.layoutInput.text
        val codeSpan = annotated.spanStyles.single { it.item.fontFamily == PiType.codeFamily }
        assertEquals(start, codeSpan.start)
        assertEquals(start + " /repo/src/Main.kt ".length, codeSpan.end)
        assertTrue(codeSpan.item.background != Color.Unspecified)
    }

    @Test
    fun inlineCodeUrlUsesTheSameTokenAndKeepsCodeBackground() {
        val url = "https://example.com/a.txt"
        fixture("见 `$url` 即可")
        val text = body(url)
        val layout = text.textLayoutResult()
        text.tapCharAt(layout.charIndexOf(url) + 9)
        compose.runOnIdle {
            assertEquals(listOf(url), urls)
            assertTrue(paths.isEmpty())
        }
        assertTrue(layout.layoutInput.text.spanStyles.any {
            it.item.fontFamily == PiType.codeFamily && it.item.background != Color.Unspecified
        })
    }
}
