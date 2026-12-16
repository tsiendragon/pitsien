package com.sam.pidash

import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.ui.live.ConversationTimeline
import com.sam.pidash.ui.live.NativeMessageCard
import com.sam.pidash.ui.live.groupConversation
import com.sam.pidash.ui.live.ConversationToolSummaryTag
import com.sam.pidash.ui.theme.PiDashTheme
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Visual contracts that remain stable while the conversation chrome gets lighter. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class ConversationVisualStyleTest {
    @get:Rule val compose = createComposeRule()

    private fun thought(id: String, count: Int = 1) =
        LiveTimelineItem(id, "assistant", "", thinkingCount = count)

    private fun step(id: String) = LiveTimelineItem(
        id = id,
        role = "tool",
        text = "读取完成",
        toolName = "read",
        toolCallId = "call-$id",
        toolArgs = """{"path":"/repo/a.kt"}""",
        status = "done",
    )

    @Test
    fun timelineThinkingIsOneQuietLabelWithStableTalkbackText() {
        compose.setContent {
            PiDashTheme {
                Surface {
                    ConversationTimeline(rows = groupConversation(listOf(thought("one"), thought("two", 2))))
                }
            }
        }
        val label = compose.onNodeWithText("思考 3 次")
        label.assertHeightIsAtLeast(16.dp)
        compose.onNodeWithContentDescription("思考 3 次").assertHeightIsAtLeast(16.dp)
        val row = compose.onNodeWithContentDescription("思考 3 次").getUnclippedBoundsInRoot()
        assertTrue("思考状态应保持小字单行，而非 48dp 工具块", (row.bottom - row.top) < 24.dp)
        compose.onAllNodesWithText("🤔", substring = true).assertCountEquals(0)
    }

    @Test
    fun alternatingToolRunShowsOneThinkingLabel() {
        val rows = groupConversation(
            listOf(thought("one"), step("first"), thought("two", 2), step("second")),
        )
        compose.setContent {
            PiDashTheme {
                Surface { ConversationTimeline(rows = rows) }
            }
        }

        compose.onNodeWithContentDescription("思考 3 次", substring = true).assertExists()
        compose.onAllNodesWithText("思考 3 次").assertCountEquals(1)
        compose.onAllNodesWithContentDescription("思考 1 次", substring = true).assertCountEquals(0)
        compose.onNodeWithTag(ConversationToolSummaryTag).assertExists()
    }

    @Test
    fun quietToolSummaryHasNoFramingHairlines() {
        val source = File("src/main/java/com/sam/pidash/ui/live/ConversationTimeline.kt").readText()
        val summary = source.substringAfter("private fun ConversationToolSummary")
            .substringBefore("/** A small four-point spark")
        assertFalse("工具摘要行不应再画上下边线", summary.contains("HorizontalDivider"))
    }

    @Test
    fun compactThinkingUsesTheSameSingleLabel() {
        compose.setContent {
            PiDashTheme {
                Surface { NativeMessageCard(thought("one", 2), {}, {}, compactAssistant = true) }
            }
        }
        compose.onNodeWithText("思考 2 次").assertExists()
        compose.onNodeWithContentDescription("思考 2 次").assertExists()
        compose.onAllNodesWithText("🤔", substring = true).assertCountEquals(0)
    }

    @Test
    fun quietToolRowKeepsItsExactDescriptionAndTouchTarget() {
        compose.setContent {
            PiDashTheme {
                Surface { ConversationTimeline(rows = groupConversation(listOf(step("one")))) }
            }
        }
        compose.onNodeWithContentDescription("查看执行步骤：1 步，读取 /repo/a.kt")
            .assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("1 步").assertExists()
    }
}
