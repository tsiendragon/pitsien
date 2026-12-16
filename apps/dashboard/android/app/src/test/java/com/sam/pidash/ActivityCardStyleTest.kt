package com.sam.pidash

import android.content.ClipboardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.sam.pidash.domain.model.LiveActivity
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.ui.live.NativeActivityCard
import com.sam.pidash.ui.live.StepListTag
import com.sam.pidash.ui.theme.PiDashTheme
import androidx.compose.runtime.CompositionLocalProvider
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The activity card shares its trace headers with the full-record page; check both look the same. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class ActivityCardStyleTest {
    @get:Rule val compose = createComposeRule()

    private fun msg(id: String, text: String = "", role: String = "assistant", thinkingCount: Int = 0) =
        LiveTimelineItem(id, role, text, thinkingCount = thinkingCount)
    private fun step(id: String, tool: String, args: String, output: String, error: Boolean = false, status: String = "done") =
        LiveTimelineItem(id, "tool", output, toolName = tool, toolCallId = "call-$id", toolArgs = args,
            isError = error, status = status)

    private fun activity() = LiveActivity(
        "turn", "本轮", "done",
        listOf(
            msg("u", "继续", "user"),
            msg("t1", thinkingCount = 1),
            step("s1", "read", """{"path":"/workspace/project/src/sudo.ts"}""", "读取完成。"),
            step("s2", "bash", """{"command":"rg -n sudo_exec src"}""", "src/sudo.ts:41"),
            msg("t2", thinkingCount = 1),
            step("s3", "bash", """{"command":"npm test"}""", "1 failed", error = true),
            msg("a", "本轮在隔离副本中完成并验证了四组候选，主 frontend 750 项基线保持一致。", thinkingCount = 1),
        ),
    )

    private fun fixture(dark: Boolean = false, scale: Float = 1f, width: Int? = null, activity: LiveActivity = activity()) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                PiDashTheme(darkTheme = dark) {
                    Surface {
                        Column(
                            Modifier.fillMaxWidth().then(if (width != null) Modifier.width(width.dp) else Modifier)
                                .verticalScroll(rememberScrollState()).padding(12.dp),
                        ) { NativeActivityCard(activity, {}) }
                    }
                }
            }
        }
    }

    @Test fun traceHeadersShareOneShapeAndFailureIsAPill() {
        fixture()
        compose.onNodeWithText("执行步骤").assertExists()
        compose.onNodeWithText("思考过程").assertDoesNotExist()
        compose.onNodeWithText("3 步 · 思考 3 次").assertExists()
        compose.onNodeWithText("1 步失败").assertExists()
        compose.onNodeWithText("全部完成").assertDoesNotExist()
        // The header is a door now, not a fold: it names the destination and shows no fold
        // chevron, so it can never read as "展开".
        compose.onNodeWithText("查看 3 个执行步骤").assertExists()
        compose.onNodeWithText("展开").assertDoesNotExist()
        compose.onNodeWithText("收起").assertDoesNotExist()
    }
    @Test fun stepsOpenInASheetInsteadOfGrowingTheFeed() {
        fixture()
        compose.onAllNodesWithText("bash").assertCountEquals(0)
        compose.onNodeWithText("执行步骤").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(StepListTag).assertExists()
        compose.onAllNodesWithText("bash").assertCountEquals(2)
        compose.onNodeWithContentDescription("关闭步骤列表").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("bash").assertCountEquals(0)
    }
    @Test fun commandOpensDetailsAndCopiesCommandAndOutputSeparately() {
        fixture()
        val command = "npm test"
        val clipboard = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        compose.onNodeWithText("执行步骤").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("第 3 步", substring = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("执行状态：失败").assertIsDisplayed()
        compose.onNodeWithText("1 failed").assertIsDisplayed()
        compose.onNodeWithText("复制命令").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(command, clipboard.primaryClip?.getItemAt(0)?.text?.toString()) }
        compose.onNodeWithText("复制输出").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("1 failed", clipboard.primaryClip?.getItemAt(0)?.text?.toString()) }
        compose.onNodeWithText("关闭").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("执行状态：失败").assertDoesNotExist()
        // Closing the detail lands back on the list, not back on the feed.
        compose.onNodeWithTag(StepListTag).assertExists()
    }

    @Test fun aRunningActivityOpensTheSameStepSheet() {
        fixture(activity = activity().copy(state = "running"))
        compose.onAllNodesWithText("bash").assertCountEquals(0)
        compose.onNodeWithText("执行步骤").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(StepListTag).assertExists()
        compose.onAllNodesWithText("bash").assertCountEquals(2)
    }

    @Test fun aStepOpensItsFullCommandInADialog() {
        fixture()
        compose.onNodeWithText("执行步骤").performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasContentDescription("第 2 步", substring = true))[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithText("步骤详情").assertExists()
        // One copy in the displayed row, one in the dialog's full command section.
        compose.onAllNodesWithText("rg -n sudo_exec src", substring = true).assertCountEquals(2)
    }

    @Test fun longStepListScrollsInsideTheSheet() {
        val manySteps = LiveActivity(
            "many", "本轮", "done",
            listOf(msg("u", "继续", "user")) + (1..24).map { n ->
                step("s$n", "bash", """{"command":"echo step $n"}""", "step $n")
            },
        )
        fixture(activity = manySteps)
        compose.onNodeWithText("执行步骤").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(StepListTag)
            .performScrollToNode(hasContentDescription("第 24 步", substring = true))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("第 24 步", substring = true).assertIsDisplayed()
    }

    @Test fun thinkingLabelHasNoExpandableThinkingContent() {
        fixture()
        compose.onNodeWithText("思考 3 次", substring = true).assertExists()
        compose.onNodeWithText("思考过程").assertDoesNotExist()
        compose.onNodeWithText("复制思考").assertDoesNotExist()
    }

    @Test fun hiddenThinkingRendersOneQuietCount() {
        val hidden = LiveActivity(
            "hidden", "本轮", "done",
            listOf(
                msg("u", "继续", "user"),
                msg("t", "", thinkingCount = 2),
                step("s", "bash", "{}", "done"),
                msg("a", "完成"),
            ),
        )
        fixture(activity = hidden)
        compose.onNodeWithText("思考 2 次", substring = true).assertExists()
        compose.onNodeWithText("🤔", substring = true).assertDoesNotExist()
        compose.onNodeWithText("思考过程").assertDoesNotExist()
    }
    @Test fun expandedStepsScreenshot() {
        fixture()
        compose.onNodeWithText("执行步骤").performClick()
        compose.waitForIdle()
        captureScreenRoboImage(File("src/test/screenshots/activity-card-steps-sheet.png"))
    }

    @Test fun longStepsWindowScreenshot() {
        val manySteps = LiveActivity(
            "many", "本轮", "done",
            listOf(msg("u", "继续", "user")) + (1..24).map { n ->
                step("s$n", "bash", """{"command":"echo step $n"}""", "step $n")
            },
        )
        fixture(activity = manySteps)
        compose.onNodeWithText("执行步骤").performClick()
        compose.waitForIdle()
        captureScreenRoboImage(File("src/test/screenshots/activity-card-steps-sheet-long.png"))
    }

    @Test fun thinkingBadgeScreenshot() {
        fixture()
        compose.onRoot().captureRoboImage("src/test/screenshots/activity-card-thinking.png")
    }

    @Test fun hiddenThinkingScreenshot() {
        val hidden = LiveActivity(
            "hidden", "本轮", "done",
            listOf(
                msg("u", "继续", "user"),
                msg("t", "", thinkingCount = 2),
                step("s", "bash", "{}", "done"),
                msg("a", "完成"),
            ),
        )
        fixture(activity = hidden)
        compose.onRoot().captureRoboImage("src/test/screenshots/activity-card-hidden-thinking.png")
    }

    @Test fun expandedStepsDarkScreenshot() {
        fixture(dark = true)
        compose.onNodeWithText("执行步骤").performClick()
        compose.waitForIdle()
        captureScreenRoboImage(File("src/test/screenshots/activity-card-steps-sheet-dark.png"))
    }

    @Test fun headerScreenshot() {
        fixture(); compose.onRoot().captureRoboImage("src/test/screenshots/activity-card.png")
    }
    @Test fun headerDarkScreenshot() {
        fixture(dark = true); compose.onRoot().captureRoboImage("src/test/screenshots/activity-card-dark.png")
    }
    @Test fun headerLargeFontScreenshot() {
        fixture(scale = 2f); compose.onRoot().captureRoboImage("src/test/screenshots/activity-card-large-font.png")
    }
    @Test @Config(qualifiers = "w600dp-h800dp-xhdpi") fun headerWideScreenshot() {
        fixture(); compose.onRoot().captureRoboImage("src/test/screenshots/activity-card-wide.png")
    }
}