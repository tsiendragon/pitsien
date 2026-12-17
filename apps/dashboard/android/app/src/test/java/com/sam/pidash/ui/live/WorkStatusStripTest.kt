package com.sam.pidash.ui.live

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.sam.pidash.data.remote.LiveSubagentRecord
import com.sam.pidash.data.remote.LiveSubagentWorkflow
import com.sam.pidash.data.remote.LiveWorkflowRecord
import com.sam.pidash.ui.common.FailureGlyphTag
import com.sam.pidash.ui.theme.PiDashTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The composer work door: aggregate text, one-line layout, glyphs and real open action. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class WorkStatusStripTest {
    @get:Rule val compose = createComposeRule()

    private fun runningWork(count: Int = 1): LiveSubagentWorkflow = LiveSubagentWorkflow(
        workflows = List(count) { index ->
            LiveWorkflowRecord(
                id = "wf-$index",
                label = if (index == 0) "发布检查" else "代码审查 $index",
                status = "running",
                currentStage = 1,
                stageCount = 3,
                taskTotal = 7,
                taskDone = 4,
            )
        },
        workflowsTotal = count,
        workflowsActive = count,
    )

    private fun pendingWork(failed: Boolean): LiveSubagentWorkflow = LiveSubagentWorkflow(
        agents = if (failed) emptyList() else listOf(
            LiveSubagentRecord("agent-1", "人工复核", "blocked", needsAttention = true),
        ),
        workflows = listOf(
            LiveWorkflowRecord("wf-failed", "发布检查", if (failed) "failed" else "completed"),
            LiveWorkflowRecord("wf-running", "代码审查", "running"),
        ),
        agentsTotal = if (failed) 0 else 1,
        agentsAttention = if (failed) 0 else 1,
        workflowsTotal = 2,
        workflowsActive = 1,
        workflowsFailed = if (failed) 1 else 0,
    )

    private fun model(work: LiveSubagentWorkflow): WorkStatusStripModel =
        workStatusStrip(work, stale = false)!!

    private fun render(
        model: WorkStatusStripModel,
        dark: Boolean = false,
        fontScale: Float = 1f,
        onOpen: () -> Unit = {},
    ) {
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale),
            ) {
                PiDashTheme(darkTheme = dark) {
                    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface) {
                        WorkStatusStrip(model, onOpen = onOpen)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun absentEmptySettledAndStaleSnapshotsLeaveNoStrip() {
        assertNull(workStatusStrip(null, stale = false))
        assertNull(workStatusStrip(LiveSubagentWorkflow(), stale = false))
        val settled = LiveSubagentWorkflow(
            workflows = listOf(LiveWorkflowRecord("wf", "发布检查", "completed")),
            workflowsTotal = 1,
        )
        assertNull(workStatusStrip(settled, stale = false))
        assertNull(workStatusStrip(runningWork(), stale = true))
    }

    @Test
    fun oneRunningWorkflowNamesItsRealProgress() {
        val model = model(runningWork())
        assertEquals("发布检查", model.focusText)
        assertEquals(" · 阶段 2/3 · 任务 4/7 完成", model.restText)
        assertEquals("发布检查 · 阶段 2/3 · 任务 4/7 完成", model.primaryText)
        assertNull(model.trailingText)
        assertTrue(model.running)
        assertFalse(model.pending)
        assertFalse(model.failed)
        assertTrue(model.description.startsWith("查看$WorkSummaryTitle"))
        assertTrue(model.description.contains("1 项运行中"))
        assertTrue(model.description.contains("阶段 2/3"))
    }

    @Test
    fun severalRunningWorkflowsKeepTheFocusAndAggregateCount() {
        val model = model(runningWork(count = 2))
        assertEquals("发布检查 等 2 项 · 阶段 2/3 · 任务 4/7 完成", model.primaryText)
        assertNull(model.trailingText)
        assertTrue(model.description.contains("2 项运行中"))
    }

    @Test
    fun failedPendingWorkWinsAndKeepsRunningCountTrailing() {
        val model = model(pendingWork(failed = true))
        assertEquals("1 项待处理 · 发布检查失败", model.primaryText)
        assertEquals("1 项进行中", model.trailingText)
        assertTrue(model.failed)
        assertTrue(model.pending)
        assertTrue(model.running)
        assertTrue(model.description.startsWith("查看$WorkSummaryTitle"))
        assertTrue(model.description.contains("1 项待处理"))
        assertTrue(model.description.contains("发布检查失败"))
        assertTrue(model.description.contains("1 项运行中"))
    }

    @Test
    fun nonFailedPendingWorkNamesItsLabelWithoutClaimingFailure() {
        val model = model(pendingWork(failed = false))
        assertEquals("人工复核待处理", model.primaryText)
        assertEquals("1 项进行中", model.trailingText)
        assertFalse(model.failed)
        assertTrue(model.pending)
        assertFalse(model.primaryText.contains("失败"))
        assertFalse(model.description.contains("失败"))
        assertTrue(model.description.contains("1 项待处理"))
        assertTrue(model.description.contains("1 项运行中"))
    }

    @Test
    fun aggregateOnlySnapshotsStillProduceSafeText() {
        val running = model(LiveSubagentWorkflow(agentsRunning = 2, agentsTotal = 2))
        assertEquals("2 项进行中", running.primaryText)
        assertTrue(running.description.contains("2 项运行中"))
        val pending = model(LiveSubagentWorkflow(agentsAttention = 2, agentsTotal = 2))
        assertEquals("2 项待处理", pending.primaryText)
        assertFalse(pending.failed)
    }

    @Test
    fun runningStripIsA48dpButtonWithTheRunningGlyph() {
        var opens = 0
        val model = model(runningWork())
        render(model, onOpen = { opens++ })
        compose.onNodeWithTag(WorkStatusStripTag)
            .assert(hasContentDescription(model.description))
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, opens)
        compose.onNodeWithText(model.primaryText, useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(WorkStatusStripRunningTag, useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(FailureGlyphTag, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun failedPendingStripUsesCrossAndNeverTheRunningPulse() {
        val model = model(pendingWork(failed = true))
        render(model)
        compose.onNodeWithText(model.primaryText, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("1 项进行中", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(FailureGlyphTag, useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(WorkStatusStripRunningTag, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun nonFailedPendingStripUsesADotWithoutFailureOrRunningTags() {
        val model = model(pendingWork(failed = false))
        render(model)
        compose.onNodeWithText("人工复核待处理", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(FailureGlyphTag, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag(WorkStatusStripRunningTag, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun longPrimaryTextDoesNotPushTrailingOntoASecondLine() {
        val work = pendingWork(failed = true).let { current ->
            current.copy(workflows = current.workflows.map { workflow ->
                if (workflow.id == "wf-failed") workflow.copy(label = "发布检查".repeat(16)) else workflow
            })
        }
        val model = model(work)
        render(model, fontScale = 2f)
        val strip = compose.onNodeWithTag(WorkStatusStripTag).getUnclippedBoundsInRoot()
        val primary = compose.onNodeWithText(model.primaryText, useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val trailing = compose.onNodeWithText("1 项进行中", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        compose.onNodeWithTag(WorkStatusStripTag).assertHeightIsAtLeast(48.dp)
        val stripHeight = strip.bottom - strip.top
        assertTrue("单行状态条不应增长到两行：$stripHeight", stripHeight <= 48.dp)
        assertEquals(primary.top.value, trailing.top.value, 0.5f)
        assertEquals(primary.bottom.value, trailing.bottom.value, 0.5f)
    }

    @Test
    fun runningLightScreenshot() {
        render(model(runningWork()))
        compose.onRoot().captureRoboImage("src/test/screenshots/work-status-strip.png")
    }

    @Test
    fun pendingLightScreenshot() {
        render(model(pendingWork(failed = true)))
        compose.onRoot().captureRoboImage("src/test/screenshots/work-status-strip-pending.png")
    }

    @Test
    fun pendingDarkScreenshot() {
        render(model(pendingWork(failed = true)), dark = true)
        compose.onRoot().captureRoboImage("src/test/screenshots/work-status-strip-dark.png")
    }
}
