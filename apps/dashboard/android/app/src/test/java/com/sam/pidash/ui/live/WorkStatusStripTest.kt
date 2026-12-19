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

    private fun mixedWork(withAttention: Boolean): LiveSubagentWorkflow = LiveSubagentWorkflow(
        agents = listOfNotNull(
            LiveSubagentRecord("agent-failed", "历史失败", "failed"),
            if (withAttention) LiveSubagentRecord("agent-1", "人工复核", "blocked", needsAttention = true) else null,
        ),
        workflows = listOf(
            LiveWorkflowRecord("wf-failed", "发布检查", "failed"),
            LiveWorkflowRecord("wf-running", "代码审查", "running"),
        ),
        agentsTotal = if (withAttention) 2 else 1,
        agentsAttention = if (withAttention) 1 else 0,
        workflowsTotal = 2,
        workflowsActive = 1,
        workflowsFailed = 1,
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
    fun absentEmptyAttentionSettledAndStaleSnapshotsLeaveNoStrip() {
        assertNull(workStatusStrip(null, stale = false))
        assertNull(workStatusStrip(LiveSubagentWorkflow(), stale = false))
        val settled = LiveSubagentWorkflow(
            workflows = listOf(LiveWorkflowRecord("wf", "发布检查", "completed")),
            workflowsTotal = 1,
        )
        assertNull(workStatusStrip(settled, stale = false))
        assertNull(workStatusStrip(LiveSubagentWorkflow(workflowsFailed = 1), stale = false))
        assertNull(workStatusStrip(LiveSubagentWorkflow(
            workflows = listOf(LiveWorkflowRecord("wf", "已暂停", "paused")),
            workflowsTotal = 1, workflowsPaused = 1,
        ), stale = false))
        assertNull(workStatusStrip(LiveSubagentWorkflow(
            agents = listOf(LiveSubagentRecord("agent", "已停滞", "idle", stalled = true)),
            agentsTotal = 1, agentsAttention = 1,
        ), stale = false))
        assertNull(workStatusStrip(runningWork(), stale = true))
    }

    @Test
    fun idleSessionHidesOnlyQueuedWorkWithoutRunningEvidence() {
        val queued = LiveSubagentWorkflow(
            agents = listOf(LiveSubagentRecord("agent", "历史受理", "queued")),
            agentsTotal = 1,
            agentsRunning = 1,
        )
        assertNull(workStatusStrip(queued, stale = false, sessionRunning = false))
        assertTrue(workStatusStrip(queued, stale = false, sessionRunning = true) != null)

        val publishedRunning = runningWork().copy(hasRunningEvidence = true)
        assertTrue(workStatusStrip(publishedRunning, stale = false, sessionRunning = false) != null)
    }

    @Test
    fun oneRunningWorkflowNamesItsRealProgress() {
        val model = model(runningWork())
        assertEquals("发布检查", model.focusText)
        assertEquals(" · 阶段 2/3 · 任务 4/7 完成", model.restText)
        assertEquals("发布检查 · 阶段 2/3 · 任务 4/7 完成", model.primaryText)
        assertTrue(model.description.startsWith("查看$WorkSummaryTitle"))
        assertTrue(model.description.contains("1 项运行中"))
        assertTrue(model.description.contains("阶段 2/3"))
    }

    @Test
    fun severalRunningWorkflowsKeepTheFocusAndAggregateCount() {
        val model = model(runningWork(count = 2))
        assertEquals("发布检查 等 2 项 · 阶段 2/3 · 任务 4/7 完成", model.primaryText)
        assertTrue(model.description.contains("2 项运行中"))
    }

    @Test
    fun runningStripContainsOnlyRunningWorkWhenAttentionAndFailureAreMixedIn() {
        listOf(false, true).forEach { withAttention ->
            val model = model(mixedWork(withAttention))
            assertEquals("代码审查", model.primaryText)
            assertTrue(model.description.startsWith("查看$WorkSummaryTitle"))
            assertFalse(model.description.contains("待处理"))
            assertFalse(model.description.contains("需关注"))
            assertFalse(model.description.contains("失败"))
            assertFalse(model.primaryText.contains("人工复核"))
            assertTrue(model.description.contains("1 项运行中"))
        }
    }

    @Test
    fun aggregateOnlySnapshotsStillProduceSafeText() {
        val running = model(LiveSubagentWorkflow(agentsRunning = 2, agentsTotal = 2))
        assertEquals("2 项进行中", running.primaryText)
        assertTrue(running.description.contains("2 项运行中"))
        assertNull(workStatusStrip(LiveSubagentWorkflow(agentsAttention = 2, agentsTotal = 2), stale = false))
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
    fun attentionAndFailedHistoryWithRunningWorkKeepTheRunningGlyph() {
        val model = model(mixedWork(withAttention = true))
        render(model)
        compose.onNodeWithText(model.primaryText, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("人工复核", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("历史失败", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag(FailureGlyphTag, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag(WorkStatusStripRunningTag, useUnmergedTree = true).assertExists()
    }

    @Test
    fun longRunningTextRemainsOnOneLineAtLargeFont() {
        val work = runningWork().let { current ->
            current.copy(workflows = current.workflows.map { workflow ->
                workflow.copy(label = "发布检查".repeat(16))
            })
        }
        val model = model(work)
        render(model, fontScale = 2f)
        val strip = compose.onNodeWithTag(WorkStatusStripTag).getUnclippedBoundsInRoot()
        compose.onNodeWithText(model.primaryText, useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(WorkStatusStripTag).assertHeightIsAtLeast(48.dp)
        val stripHeight = strip.bottom - strip.top
        assertTrue("单行状态条不应增长到两行：$stripHeight", stripHeight <= 48.dp)
    }

    @Test
    fun runningLightScreenshot() {
        render(model(runningWork()))
        compose.onRoot().captureRoboImage("src/test/screenshots/work-status-strip.png")
    }

    @Test
    fun mixedWorkLightScreenshotShowsOnlyRunningWork() {
        render(model(mixedWork(withAttention = true)))
        compose.onRoot().captureRoboImage("src/test/screenshots/work-status-strip-pending.png")
    }

    @Test
    fun mixedWorkDarkScreenshotShowsOnlyRunningWork() {
        render(model(mixedWork(withAttention = true)), dark = true)
        compose.onRoot().captureRoboImage("src/test/screenshots/work-status-strip-dark.png")
    }
}
