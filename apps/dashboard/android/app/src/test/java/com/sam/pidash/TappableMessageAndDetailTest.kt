package com.sam.pidash

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.style.TextDecoration
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.ui.live.MessageContentSheet
import com.sam.pidash.ui.live.NativeMessageCard
import com.sam.pidash.ui.live.StepDetailDialog
import com.sam.pidash.ui.live.ThinkingDetailDialog
import com.sam.pidash.ui.markdown.TappableText
import com.sam.pidash.ui.markdown.charIndexOf
import com.sam.pidash.ui.markdown.tapCharAt
import com.sam.pidash.ui.markdown.textLayoutResult
import com.sam.pidash.ui.theme.PiDashTheme
import com.sam.pidash.ui.theme.PiType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Path/URL taps in user messages, the full-content sheet and activity detail dialogs. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi", shadows = [CopySelectionMagnifier::class])
class TappableMessageAndDetailTest {
    @get:Rule val compose = createComposeRule()

    private val paths = mutableListOf<String>()
    private val urls = mutableListOf<String>()
    private val toolbar = SelectionProbeToolbar()

    private fun fixture(content: @Composable () -> Unit) {
        paths.clear()
        urls.clear()
        compose.setContent {
            CompositionLocalProvider(LocalTextToolbar provides toolbar) {
                PiDashTheme { Surface { content() } }
            }
        }
        compose.waitForIdle()
    }

    private fun item(text: String, role: String = "user") = LiveTimelineItem("message", role, text)

    private fun text(text: String): SemanticsNodeInteraction = compose.onNodeWithText(text, substring = true)

    private fun assertUserTaps(compact: Boolean) {
        val source = "打开 /repo/README.md 或 https://example.com/docs"
        fixture {
            NativeMessageCard(
                item = item(source),
                onOpenPath = { paths += it },
                onOpenUrl = { urls += it },
                compactUser = compact,
            )
        }
        val node = text(source)
        val layout = node.textLayoutResult()

        node.tapCharAt(layout.charIndexOf("打开"))
        compose.runOnIdle { assertTrue(paths.isEmpty() && urls.isEmpty()) }
        node.tapCharAt(layout.charIndexOf("/repo/README.md") + 3)
        compose.runOnIdle { assertEquals(listOf("/repo/README.md"), paths) }
        node.tapCharAt(layout.charIndexOf("https://example.com/docs") + 9)
        compose.runOnIdle { assertEquals(listOf("https://example.com/docs"), urls) }
    }

    @Test
    fun compactUserBubbleOpensBothPathAndUrl() = assertUserTaps(compact = true)

    @Test
    fun ordinaryUserBubbleOpensBothPathAndUrl() = assertUserTaps(compact = false)

    @Test
    fun userTextStaysVerbatimInsteadOfBecomingMarkdown() {
        val source = "保留 **两个星号** 与 /repo/README.md"
        fixture {
            NativeMessageCard(item(source), { paths += it }, { urls += it }, compactUser = true)
        }
        val node = text(source)
        val layout = node.textLayoutResult()
        node.tapCharAt(layout.charIndexOf("/repo/README.md"))
        compose.runOnIdle { assertEquals(listOf("/repo/README.md"), paths) }
    }

    @Test
    fun userBubbleKeepsItsForegroundAndFont() {
        val compactSource = "紧凑气泡 /repo/README.md 与 https://example.com/compact"
        val ordinarySource = "普通气泡 /repo/README.md 与 https://example.com/ordinary"
        var compactForeground = Color.Unspecified
        var ordinaryForeground = Color.Unspecified
        compose.setContent {
            PiDashTheme {
                Surface {
                    androidx.compose.foundation.layout.Column {
                        compactForeground = MaterialTheme.colorScheme.onPrimaryContainer
                        ordinaryForeground = MaterialTheme.colorScheme.onPrimary
                        NativeMessageCard(item(compactSource), { paths += it }, { urls += it }, compactUser = true)
                        NativeMessageCard(item(ordinarySource), { paths += it }, { urls += it }, compactUser = false)
                    }
                }
            }
        }
        compose.waitForIdle()
        assertUserBubbleForeground(compactSource, compactForeground, compact = true)
        assertUserBubbleForeground(ordinarySource, ordinaryForeground, compact = false)
    }

    private fun assertUserBubbleForeground(source: String, expected: Color, compact: Boolean) {
        val layout = text(source).textLayoutResult()
        val annotated = layout.layoutInput.text
        assertEquals(PiType.userMessage.copy(color = expected), layout.layoutInput.style)
        assertEquals(expected, layout.layoutInput.style.color)
        assertTrue("路径前的普通文字不应加颜色区间", annotated.spanStyles.none {
            it.start == 0 && it.item.color != Color.Unspecified
        })
        listOf("/repo/README.md", "https://example.com/${if (compact) "compact" else "ordinary"}").forEach { token ->
            val start = layout.charIndexOf(token)
            val span = annotated.spanStyles.single { it.start == start && it.end == start + token.length }
            assertEquals("${if (compact) "compactUser" else "user"} 的 $token 应继承气泡前景", Color.Unspecified, span.item.color)
            assertEquals(TextDecoration.Underline, span.item.textDecoration)
        }
    }

    @Test
    @Config(instrumentedPackages = ["androidx.compose.ui.platform"])
    fun detailLongPressStillOffersTextSelection() {
        val source = "思考 /repo/Thought.kt"
        fixture {
            androidx.compose.foundation.text.selection.SelectionContainer {
                TappableText(
                    source,
                    style = PiType.mono,
                    color = MaterialTheme.colorScheme.onSurface,
                    onOpenPath = { paths += it },
                    onOpenUrl = { urls += it },
                )
            }
        }
        val node = text(source)
        node.performTouchInput { longClick(center) }
        compose.runOnIdle {
            assertTrue(toolbar.copy != null)
            assertTrue(paths.isEmpty())
        }
    }

    @Test
    fun plainTextSelectionProbeControl() {
        val source = "思考 /repo/Thought.kt"
        fixture {
            androidx.compose.foundation.text.selection.SelectionContainer {
                androidx.compose.material3.Text(source)
            }
        }
        text(source).performTouchInput { longClick(center) }
        compose.runOnIdle { assertTrue(toolbar.copy != null) }
    }

    @Test
    fun fullContentSheetOpensBothPathAndUrl() {
        val source = "打开 /repo/README.md 或 https://example.com/docs"
        fixture {
            MessageContentSheet(
                item = item(source),
                onDismiss = {},
                onOpenPath = { paths += it },
                onOpenUrl = { urls += it },
            )
        }
        val node = text(source)
        val layout = node.textLayoutResult()
        node.tapCharAt(layout.charIndexOf("/repo/README.md") + 2)
        compose.runOnIdle { assertEquals(listOf("/repo/README.md"), paths) }
        node.tapCharAt(layout.charIndexOf("https://example.com/docs") + 8)
        compose.runOnIdle { assertEquals(listOf("https://example.com/docs"), urls) }
    }

    @Test
    fun stepCommandAndOutputAreTappableAndExistingOpenersRemain() {
        val command = "cat /repo/README.md"
        val output = "已写入 /tmp/result.txt\n详见 https://example.com/result"
        fixture {
            StepDetailDialog(
                item = LiveTimelineItem(
                    id = "step",
                    role = "tool",
                    text = output,
                    toolName = "bash",
                    toolArgs = """{"command":"$command","description":"读取文件"}""",
                ),
                onDismiss = {},
                onOpenPath = { paths += it },
                onOpenUrl = { urls += it },
            )
        }
        val commandNode = text(command)
        commandNode.performScrollTo().tapCharAt(commandNode.textLayoutResult().charIndexOf("/repo/README.md") + 4)
        compose.runOnIdle { assertEquals(listOf("/repo/README.md"), paths) }

        val outputNode = text(output)
        outputNode.performScrollTo().tapCharAt(outputNode.textLayoutResult().charIndexOf("/tmp/result.txt") + 4)
        compose.runOnIdle { assertEquals(listOf("/repo/README.md", "/tmp/result.txt"), paths) }
        outputNode.performScrollTo().tapCharAt(outputNode.textLayoutResult().charIndexOf("https://example.com/result") + 8)
        compose.runOnIdle { assertEquals(listOf("https://example.com/result"), urls) }

        text("打开文件预览：/repo/README.md").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf("/repo/README.md", "/tmp/result.txt", "/repo/README.md"), paths)
        }
        text("步骤详情").assertExists()
    }

    @Test
    fun thinkingBodyOpensPathAndUrl() {
        val source = "检查 /repo/Thought.kt 和 https://example.com/thought"
        fixture {
            ThinkingDetailDialog(
                text = source,
                onDismiss = {},
                onOpenPath = { paths += it },
                onOpenUrl = { urls += it },
            )
        }
        val node = text(source)
        val layout = node.textLayoutResult()
        node.tapCharAt(layout.charIndexOf("/repo/Thought.kt") + 4)
        compose.runOnIdle { assertEquals(listOf("/repo/Thought.kt"), paths) }
        node.tapCharAt(layout.charIndexOf("https://example.com/thought") + 4)
        compose.runOnIdle { assertEquals(listOf("https://example.com/thought"), urls) }
    }
}

private class SelectionProbeToolbar : TextToolbar {
    override var status = TextToolbarStatus.Hidden
    var copy: (() -> Unit)? = null

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        copy = onCopyRequested
        status = TextToolbarStatus.Shown
    }

    override fun hide() {
        status = TextToolbarStatus.Hidden
    }
}
