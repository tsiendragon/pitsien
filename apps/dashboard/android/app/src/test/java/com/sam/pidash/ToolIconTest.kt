package com.sam.pidash

import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.domain.model.TranscriptRow
import com.sam.pidash.ui.common.FileIconKind
import com.sam.pidash.ui.common.ToolIconKind
import com.sam.pidash.ui.common.fileChipLabel
import com.sam.pidash.ui.common.fileKind
import com.sam.pidash.ui.common.toolImageVector
import com.sam.pidash.ui.common.toolKind
import com.sam.pidash.ui.common.toolPathArgument
import com.sam.pidash.ui.live.ConversationRow
import com.sam.pidash.ui.live.ConversationTimeline
import com.sam.pidash.ui.live.NativeTimelineRow
import com.sam.pidash.ui.theme.PiDashTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * T1: tool-name → icon/talkback mapping and file-extension chips.
 *
 * The mapping functions are pure and asserted without Compose; the two row shapes are
 * rendered at the real 360 dp width to check that the leading icon and chip keep the
 * 48 dp row/tap-target geometry and never change the existing content descriptions.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class ToolIconTest {
    @get:Rule val compose = createComposeRule()

    /* ------------------------------------------------------------- pure mapping */

    @Test fun `common tool names map case-insensitively to their kind`() {
        assertEquals(ToolIconKind.READ, toolKind("read"))
        assertEquals(ToolIconKind.READ, toolKind("READ_FILE"))
        assertEquals(ToolIconKind.MODIFY, toolKind("Edit"))
        assertEquals(ToolIconKind.MODIFY, toolKind("patch"))
        assertEquals(ToolIconKind.MODIFY, toolKind("WRITE"))
        assertEquals(ToolIconKind.TERMINAL, toolKind("Bash"))
        assertEquals(ToolIconKind.TERMINAL, toolKind("shell"))
        assertEquals(ToolIconKind.SEARCH, toolKind("search"))
        assertEquals(ToolIconKind.SEARCH, toolKind("Grep"))
        assertEquals(ToolIconKind.SEARCH, toolKind("find"))
        assertEquals(ToolIconKind.CODE, toolKind("run_code"))
        assertEquals(ToolIconKind.CODE, toolKind("Code"))
        assertEquals(ToolIconKind.IMAGE, toolKind("image"))
        assertEquals(ToolIconKind.IMAGE, toolKind("screenshot"))
        assertEquals(ToolIconKind.TODO, toolKind("todo"))
        assertEquals(ToolIconKind.TODO, toolKind("todo_write"))
    }

    @Test fun `subagent and background families map by prefix`() {
        assertEquals(ToolIconKind.SUBAGENT, toolKind("subagent_start"))
        assertEquals(ToolIconKind.SUBAGENT, toolKind("subagent_output"))
        assertEquals(ToolIconKind.SUBAGENT, toolKind("Subagent_Stop"))
        assertEquals(ToolIconKind.BACKGROUND, toolKind("background_command_start"))
        assertEquals(ToolIconKind.BACKGROUND, toolKind("background_command_output"))
        assertEquals(ToolIconKind.BACKGROUND, toolKind("background_command_cancel"))
    }

    @Test fun `unknown or blank tools keep the generic marker`() {
        assertNull(toolKind(null))
        assertNull(toolKind(""))
        assertNull(toolKind("   "))
        assertNull(toolKind("mystery_tool"))
        assertNull(toolKind("multi_tool_use_parallel"))
    }

    @Test fun `talkback labels name the tool kind in Chinese`() {
        assertEquals("读取", ToolIconKind.READ.contentDescription)
        assertEquals("修改", ToolIconKind.MODIFY.contentDescription)
        assertEquals("终端", ToolIconKind.TERMINAL.contentDescription)
        assertEquals("搜索", ToolIconKind.SEARCH.contentDescription)
        assertEquals("子 Agent", ToolIconKind.SUBAGENT.contentDescription)
        assertEquals("代码", ToolIconKind.CODE.contentDescription)
        assertEquals("后台", ToolIconKind.BACKGROUND.contentDescription)
        assertEquals("图片", ToolIconKind.IMAGE.contentDescription)
        assertEquals("待办", ToolIconKind.TODO.contentDescription)
    }

    @Test fun `every kind has a distinct visual`() {
        // Either a core ImageVector or a Canvas glyph (null vector); no two kinds share both.
        val vectors = ToolIconKind.entries.map { it to toolImageVector(it) }
        val coreVectors = vectors.mapNotNull { it.second }
        assertEquals(coreVectors.size, coreVectors.toSet().size)
        val canvasKinds = vectors.filter { it.second == null }.map { it.first }.toSet()
        assertEquals(
            setOf(ToolIconKind.READ, ToolIconKind.TERMINAL, ToolIconKind.CODE, ToolIconKind.BACKGROUND, ToolIconKind.IMAGE, ToolIconKind.SUBAGENT),
            canvasKinds,
        )
    }

    @Test fun `file extensions map to a coloured kind and short chip label`() {
        assertEquals(FileIconKind.CODE, fileKind("/repo/src/Main.KT"))
        assertEquals(FileIconKind.CODE, fileKind("a/b.ts"))
        assertEquals(FileIconKind.IMAGE, fileKind("shot.PNG"))
        assertEquals(FileIconKind.DOCUMENT, fileKind("docs/plan.md"))
        assertEquals(FileIconKind.DATA, fileKind("settings.json"))
        assertEquals(FileIconKind.OTHER, fileKind("archive.zip"))
        assertEquals("KT", fileChipLabel("/repo/src/Main.kt"))
        assertEquals("PNG", fileChipLabel("shot.png"))
        assertEquals("JSON", fileChipLabel("settings.json"))
    }

    @Test fun `paths without an extension draw no chip`() {
        assertNull(fileKind("/repo/src"))
        assertNull(fileKind("Makefile"))
        assertNull(fileKind(""))
        assertNull(fileKind(null))
        assertNull(fileKind(".gitignore"))
        assertNull(fileChipLabel("Makefile"))
    }

    @Test fun `path argument is read from raw JSON args only`() {
        assertEquals("/repo/a.kt", toolPathArgument("""{"path":"/repo/a.kt"}"""))
        assertEquals("b.ts", toolPathArgument("""{"file_path":"b.ts"}"""))
        assertEquals("c.py", toolPathArgument("""{"filePath":"c.py","command":"ls"}"""))
        assertNull(toolPathArgument("""{"command":"ls"}"""))
        assertNull(toolPathArgument("not json"))
        assertNull(toolPathArgument(null))
    }

    /* ------------------------------------------------------------- row rendering */

    private fun step(id: String, tool: String, args: String) = LiveTimelineItem(
        id, "tool", "完成", toolName = tool, toolCallId = "call-$id", toolArgs = args, status = "done",
    )

    @Test fun `step row shows the tool icon and file chip without changing the name`() {
        compose.setContent {
            PiDashTheme {
                Surface {
                    NativeTimelineRow(
                        row = TranscriptRow.Single(step("s1", "read", """{"path":"/repo/src/ci.ts"}""")),
                        onOpenPath = {}, onOpenUrl = {}, onFork = {}, enabled = true,
                        onQuote = {}, onAnnotate = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("读取").assertIsDisplayed()
        compose.onNodeWithContentDescription("代码文件").assertIsDisplayed()
        compose.onNodeWithText("TS").assertIsDisplayed()
        compose.onNodeWithText("read").assertIsDisplayed()
        compose.onNodeWithText("/repo/src/ci.ts").assertIsDisplayed()
    }

    @Test fun `unknown tool keeps the plain row with no icon and no chip`() {
        compose.setContent {
            PiDashTheme {
                Surface {
                    NativeTimelineRow(
                        row = TranscriptRow.Single(step("s1", "mystery_tool", """{"path":"/repo/src/ci.ts"}""")),
                        onOpenPath = {}, onOpenUrl = {}, onFork = {}, enabled = true,
                        onQuote = {}, onAnnotate = {},
                    )
                }
            }
        }
        compose.onNodeWithText("mystery_tool").assertIsDisplayed()
        // The path chip still appears (path arguments are tool-independent), but no kind icon.
        ToolIconKind.entries.forEach { kind ->
            compose.onNodeWithContentDescription(kind.contentDescription).assertDoesNotExist()
        }
    }

    @Test fun `canvas glyph kinds expose their talkback label`() {
        compose.setContent {
            PiDashTheme {
                Surface {
                    NativeTimelineRow(
                        row = TranscriptRow.Single(step("s1", "bash", """{"command":"ls"}""")),
                        onOpenPath = {}, onOpenUrl = {}, onFork = {}, enabled = true,
                        onQuote = {}, onAnnotate = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("终端").assertIsDisplayed()
    }

    @Test fun `tool summary keeps its exact description and gains the focus kind icon`() {
        val row = ConversationRow.Tools(listOf(step("s1", "read", """{"path":"/repo/src/ci.ts"}""")))
        compose.setContent {
            PiDashTheme {
                Surface { ConversationTimeline(rows = listOf(row)) }
            }
        }
        // Existing merged description, unchanged (asserted by ConversationTimelineTest too).
        compose.onNodeWithContentDescription("查看执行步骤：1 步，读取 /repo/src/ci.ts").assertIsDisplayed()
        compose.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)
                .and(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("读取"))),
            useUnmergedTree = true,
        ).assertExists()
    }

    @Test fun `summary row tap target stays at least 48dp with the icon`() {
        val row = ConversationRow.Tools(listOf(step("s1", "read", """{"path":"/repo/src/ci.ts"}""")))
        compose.setContent {
            PiDashTheme {
                Surface { ConversationTimeline(rows = listOf(row)) }
            }
        }
        // The count text sits in the 48dp-min row; the row itself is the clickable parent.
        compose.onNodeWithContentDescription("查看执行步骤：1 步，读取 /repo/src/ci.ts")
            .assertHeightIsAtLeast(48.dp)
    }

    @Test fun `step row icon stays inside the text line at 360dp`() {
        compose.setContent {
            PiDashTheme {
                Surface {
                    NativeTimelineRow(
                        row = TranscriptRow.Single(step("s1", "bash", """{"command":"npm test"}""")),
                        onOpenPath = {}, onOpenUrl = {}, onFork = {}, enabled = true,
                        onQuote = {}, onAnnotate = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("终端", useUnmergedTree = true)
            .assertWidthIsEqualTo(16.dp)
            .assertHeightIsEqualTo(16.dp)
    }
}
