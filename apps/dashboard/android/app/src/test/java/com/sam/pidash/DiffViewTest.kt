package com.sam.pidash

import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.ui.live.DiffLine
import com.sam.pidash.ui.live.DiffLineKind
import com.sam.pidash.ui.live.DiffView
import com.sam.pidash.ui.live.DiffViewTag
import com.sam.pidash.ui.live.NativeStepCard
import com.sam.pidash.ui.live.diffStats
import com.sam.pidash.ui.live.isDiffToolName
import com.sam.pidash.ui.live.parseUnifiedDiff
import com.sam.pidash.ui.theme.PiDashTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class DiffViewTest {
    @get:Rule val compose = createComposeRule()

    private val unified = """
        --- a/src/App.kt
        +++ b/src/App.kt
        @@ -1,3 +1,3 @@
         class App {
        -    val old = true
        +    val new = false
         }
    """.trimIndent()

    @Test fun `unified diff counts changes but never file headers`() {
        val lines = parseUnifiedDiff(unified)
        assertEquals(
            listOf(
                DiffLineKind.HEADER, DiffLineKind.HEADER, DiffLineKind.HUNK,
                DiffLineKind.CONTEXT, DiffLineKind.REMOVED, DiffLineKind.ADDED,
                DiffLineKind.CONTEXT,
            ),
            lines.map { it.kind },
        )
        assertEquals(unified.lines(), lines.map { it.text })
        assertEquals(1, diffStats(lines).added)
        assertEquals(1, diffStats(lines).removed)
        assertEquals("+1 -1", diffStats(lines).summary)
    }

    @Test fun `git diff metadata and newline marker stay out of stats`() {
        val lines = parseUnifiedDiff(
            "diff --git a/a.txt b/a.txt\n" +
                "index 1234567..89abcde 100644\n" +
                "--- a/a.txt\n+++ b/a.txt\n" +
                "@@ -1 +1,2 @@\n-old\n+new\n+second\n\\ No newline at end of file",
        )
        assertEquals(DiffLineKind.HEADER, lines[0].kind)
        assertEquals(DiffLineKind.HEADER, lines[1].kind)
        assertEquals(DiffLineKind.HEADER, lines.last().kind)
        assertEquals(2, diffStats(lines).added)
        assertEquals(1, diffStats(lines).removed)
    }

    @Test fun `unified header omits line counts and preserves blank context`() {
        val lines = parseUnifiedDiff("--- a/x\n+++ b/x\n@@ -2 +2 @@\n \n-a\n+b")
        assertEquals(DiffLineKind.HUNK, lines[2].kind)
        assertEquals(DiffLine(DiffLineKind.CONTEXT, " "), lines[3])
        assertEquals(1, diffStats(lines).added)
        assertEquals(1, diffStats(lines).removed)
    }

    @Test fun `ordinary output needs a structural diff anchor`() {
        assertTrue(parseUnifiedDiff("生成完成\n+ 保留这个提示\n- 这不是删除").isEmpty())
        assertTrue(parseUnifiedDiff("").isEmpty())
        assertTrue(parseUnifiedDiff("   ").isEmpty())
        assertFalse(diffStats(parseUnifiedDiff("--- a/x\n+++ b/x\n@@ -1 +1 @@\n same")).hasChanges)
    }

    @Test fun `surrounding output and CRLF source are retained`() {
        val lines = parseUnifiedDiff("修改结果：\r\n--- a/x\r\n+++ b/x\r\n@@ -1 +1 @@\r\n-a\r\n+b\r\n完成\r\n")
        assertEquals("修改结果：", lines.first().text)
        assertEquals("完成", lines.last().text)
        assertEquals(1, diffStats(lines).added)
        assertEquals(1, diffStats(lines).removed)
    }

    @Test fun `tool family is deliberately narrow`() {
        assertTrue(isDiffToolName("edit"))
        assertTrue(isDiffToolName("apply_patch"))
        assertTrue(isDiffToolName("write_file"))
        assertFalse(isDiffToolName("read"))
        assertFalse(isDiffToolName(null))
    }

    @Test fun `diff view has compact summary semantics in light theme`() =
        assertDiffView(dark = false)

    @Test fun `diff view has compact summary semantics in dark theme`() =
        assertDiffView(dark = true)

    private fun assertDiffView(dark: Boolean) {
        compose.setContent {
            PiDashTheme(darkTheme = dark) { Surface { DiffView(parseUnifiedDiff(unified)) } }
        }
        compose.onNodeWithTag(DiffViewTag).assertIsDisplayed()
        compose.onNodeWithContentDescription("代码变更：新增 1 行，删除 1 行").assertIsDisplayed()
        compose.onNodeWithText("@@ -1,3 +1,3 @@").assertIsDisplayed()
        compose.onNodeWithText("-    val old = true").assertIsDisplayed()
        compose.onNodeWithText("+    val new = false").assertIsDisplayed()
    }

    @Test fun `native step card routes edit diff output to diff view`() {
        val item = LiveTimelineItem(
            id = "edit-result", role = "toolResult", text = unified,
            toolName = "edit", toolArgs = "{\"path\":\"src/App.kt\"}", status = "done",
        )
        compose.setContent {
            PiDashTheme { Surface { NativeStepCard(item, onOpenPath = {}, onOpenUrl = {}) } }
        }
        compose.onNodeWithContentDescription("展开记录").performClick()
        compose.onNodeWithTag(DiffViewTag).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("代码变更：新增 1 行，删除 1 行").assertIsDisplayed()
        compose.onNodeWithText("复制输出").assertIsDisplayed()
    }

    @Test fun `read tool output keeps markdown rendering`() {
        val readDiff = LiveTimelineItem(
            id = "read-result", role = "toolResult", text = unified,
            toolName = "read", toolArgs = "{\"path\":\"src/App.kt\"}", status = "done",
        )
        compose.setContent {
            PiDashTheme { Surface { NativeStepCard(readDiff, onOpenPath = {}, onOpenUrl = {}) } }
        }
        compose.onNodeWithContentDescription("展开记录").performClick()
        compose.onNodeWithTag(DiffViewTag).assertDoesNotExist()
        compose.onNodeWithText("复制输出").assertIsDisplayed()
    }

    @Test fun `edit output without changed lines keeps markdown rendering`() {
        val noChanges = LiveTimelineItem(
            id = "no-changes", role = "toolResult", toolName = "patch",
            text = "--- a/x\n+++ b/x\n@@ -1 +1 @@\n unchanged", status = "done",
        )
        compose.setContent {
            PiDashTheme { Surface { NativeStepCard(noChanges, onOpenPath = {}, onOpenUrl = {}) } }
        }
        compose.onNodeWithContentDescription("展开输出").performClick()
        compose.onNodeWithTag(DiffViewTag).assertDoesNotExist()
    }
}
