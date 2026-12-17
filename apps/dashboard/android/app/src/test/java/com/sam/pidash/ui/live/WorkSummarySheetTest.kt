package com.sam.pidash.ui.live

import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.sam.pidash.data.remote.LiveSubagentRecord
import com.sam.pidash.data.remote.LiveSubagentWorkflow
import com.sam.pidash.domain.model.LiveWorkCompletion
import com.sam.pidash.data.remote.LiveWorkflowRecord
import com.sam.pidash.ui.common.FailureGlyphTag
import com.sam.pidash.ui.theme.PiDashTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The read-only 子 Agent / 工作流 sheet.
 *
 * Rules this file enforces:
 * - every completion the snapshot carries is listed, even when the same job is also a live row
 *   above (the count stays de-duplicated);
 * - the section is titled 结果记录 because it also lists failures — the title never claims the
 *   row below it only holds finished work;
 * - a completion row's glyph follows its real status: a failed record never shows the check;
 * - a completion body is shown only when the record really has one, otherwise the row says the
 *   interface did not provide one;
 * - a stale snapshot stays read-only and still shows what was recorded;
 * - nothing here becomes a command surface, and rows/actions stay at least 48 dp at 200 % font
 *   scale.
 *
 * Screenshots use `captureScreenRoboImage`: a `ModalBottomSheet` lives in its own window.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class WorkSummarySheetTest {
    @get:Rule val compose = createComposeRule()

    /* ------------------------------------------------------------- fixtures */

    private fun work(
        withBody: Boolean = true,
        staleJobs: Boolean = false,
        settledOnly: Boolean = false,
    ): LiveSubagentWorkflow {
        val agent = LiveSubagentRecord(
            "work-a",
            "核对登录流程",
            if (staleJobs) "completed" else "running",
        )
        val completions = listOf(
            LiveWorkCompletion(
                workId = "work-a",
                kind = "agent",
                status = "completed",
                sessionId = "sess-1",
                runId = "run-1",
                output = if (withBody) "登录流程核对完成：三条路径全部通过。" else null,
            ),
            LiveWorkCompletion(workId = "work-b", kind = "workflow", status = "failed"),
        )
        return LiveSubagentWorkflow(
            agents = if (settledOnly) emptyList() else listOf(agent),
            workflows = emptyList(),
            agentsTotal = if (settledOnly) 0 else 1,
            agentsRunning = if (staleJobs || settledOnly) 0 else 1,
            agentsAttention = 0,
            workflowsTotal = 0,
            completions = completions,
        )
    }

    private fun fixture(scale: Float = 1f, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = scale),
            ) {
                PiDashTheme {
                    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface) {
                        Column(Modifier.padding(vertical = 8.dp)) { content() }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun open(work: LiveSubagentWorkflow, stale: Boolean = false, scale: Float = 1f) {
        fixture(scale) {
            WorkSummarySheet(work = work, stale = stale, onDismiss = {})
        }
        compose.onNodeWithTag(WorkSummarySheetTag).assertExists()
        compose.waitForIdle()
    }

    /* ---------------------------------------------------------------- tests */

    @Test
    fun listedJobKeepsItsCompletionRowAndTheCountStaysDeDuplicated() {
        open(work(withBody = true))
        // The live row says what is happening; the completion row below says what came back —
        // the same job appears in both on purpose, because it is both.
        compose.onAllNodesWithText("核对登录流程").assertCountEquals(2)
        compose.onNodeWithTag(WorkSummarySheetTag)
            .performScrollToNode(hasText("$WorkResultSectionTitle · 2"))
        compose.onNodeWithText("$WorkResultSectionTitle · 2").assertExists()
        // The section holds a failed record too, so the old "已完成的工作" wording is gone.
        compose.onAllNodesWithText("已完成的工作 · 2").assertCountEquals(0)
        // Not hidden just because the record is still listed above: the completion falls back
        // to the job's own id as its title, and carries the body it really received.
        compose.onNodeWithText("work-a").assertExists()
        compose.onNodeWithText("登录流程核对完成：三条路径全部通过。").assertExists()
        // work-a is already listed as an agent row, so the completed count stays one per job:
        // work-a settles the agent row, work-b is the one completion not listed above.
        assertEquals(1, liveWorkSummary(work(withBody = true)).completed)
        assertEquals(2, liveWorkSummary(work(settledOnly = true)).completed)
    }

    @Test
    fun clickedCompletionOutsideTheSnapshotLimitKeepsItsBodyInTheSheet() {
        val completions = (1..6).map { index ->
            LiveWorkCompletion(
                workId = "work-$index",
                kind = "workflow",
                status = "completed",
                output = "第 $index 条真实结果正文",
            )
        }
        val current = LiveSubagentWorkflow(completions = completions.takeLast(5))
        val clicked = completions.first()
        val focused = focusedWork(current, clicked.workId, clicked)
        assertEquals(clicked, focused.completions.first())
        assertTrue(focused.completions.any { it.workId == clicked.workId })
        open(focused)
        compose.onNodeWithTag(WorkSummarySheetTag)
            .performScrollToNode(hasText("第 1 条真实结果正文"))
        compose.onNodeWithText("第 1 条真实结果正文").assertExists()
    }

    @Test
    fun agentFocusKeepsItsOriginalFilteringWithoutACompletionSelection() {
        val current = work()
        val focused = focusedWork(current, "work-a", selectedCompletion = null)
        assertEquals(listOf("work-a"), focused.agents.map { it.id })
        assertEquals(listOf("work-a"), focused.completions.map { it.workId })
    }

    @Test
    fun aCompletionWithoutABodySaysSoInsteadOfInventingOne() {
        open(work(withBody = false, settledOnly = false))
        compose.onNodeWithTag(WorkSummarySheetTag).performScrollToNode(hasText(WorkOutputMissing))
        // Neither completion carries a body: two honest hints, no invented text.
        compose.onAllNodesWithText(WorkOutputMissing).assertCountEquals(2)
        // The statuses they really reported are still written out.
        compose.onAllNodesWithText("已完成").assertCountEquals(1)
        compose.onAllNodesWithText("失败").assertCountEquals(1)
        compose.onAllNodesWithText("结果").assertCountEquals(0)
    }

    @Test
    fun aFailedCompletionShowsTheErrorGlyphNotACheck() {
        open(work(withBody = true))
        compose.onNodeWithTag(WorkSummarySheetTag)
            .performScrollToNode(hasText("$WorkResultSectionTitle · 2"))
        // The one failed record (work-b) gets the error dot and the word 失败;
        // the completed one keeps the check. Neither state is colour-only.
        compose.onAllNodesWithTag(CompletionGlyphFailedTag).assertCountEquals(1)
        compose.onAllNodesWithTag(CompletionGlyphDoneTag).assertCountEquals(1)
        compose.onNodeWithText("失败").assertExists()
    }

    @Test
    fun failedAgentKeepsItsFailureRowWithoutBecomingPending() {
        val failed = LiveSubagentRecord("work-failed", "历史失败", "failed")
        val paused = com.sam.pidash.data.remote.LiveWorkflowRecord("wf-paused", "等待继续", "paused")
        val current = LiveSubagentWorkflow(
            agents = listOf(failed), agentsTotal = 1,
            workflows = listOf(paused), workflowsTotal = 1, workflowsPaused = 1,
        )
        val summary = liveWorkSummary(current)
        assertEquals(0, summary.agentsPending)
        assertEquals(1, summary.workflowsPending)
        assertEquals(1, summary.pending)
        assertEquals(listOf("等待继续"), summary.pendingItems.map { it.label })
        open(current)
        compose.onNodeWithText("历史失败").assertExists()
        compose.onAllNodesWithText("失败").assertCountEquals(1)
        compose.onNodeWithTag(FailureGlyphTag, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("1 项需关注").assertExists()
    }

    @Test
    fun staleSnapshotStaysReadOnlyAndKeepsTheRecordedRows() {
        open(work(withBody = true, staleJobs = true, settledOnly = true), stale = true)
        compose.onNodeWithText("快照来自上次同步，状态可能已经变化；重新连接后自动更新。").assertExists()
        compose.onNodeWithTag(WorkSummarySheetTag)
            .performScrollToNode(hasText("$WorkResultSectionTitle · 2"))
        compose.onNodeWithText("登录流程核对完成：三条路径全部通过。").assertExists()
        // Still no command surface: the sheet only points at the Workbench.
        compose.onNodeWithTag(WorkSummarySheetTag)
            .performScrollToNode(hasText("只读：启动、重试、暂停和审批仍在 Pi Workbench 中操作。"))
        compose.onNodeWithText("只读：启动、重试、暂停和审批仍在 Pi Workbench 中操作。").assertExists()
    }

    @Test
    fun largeFontKeepsTheCloseTargetAt48dpAndRowsReadable() {
        open(work(withBody = true), scale = 2f)
        compose.onNodeWithContentDescription("关闭$WorkSummaryTitle").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag(WorkSummarySheetTag)
            .performScrollToNode(hasText("$WorkResultSectionTitle · 2"))
        compose.onNodeWithText("登录流程核对完成：三条路径全部通过。").assertExists()
        capture("work-summary-sheet-large-font.png")
    }

    @Test
    fun closingTheSheetOnlyReportsTheDismiss() {
        var dismissals = 0
        fixture {
            WorkSummarySheet(work = work(), stale = false, onDismiss = { dismissals++ })
        }
        compose.onNodeWithContentDescription("关闭$WorkSummaryTitle")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        compose.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test
    fun theSheetRendersTheCompletionListAsAScreenshot() {
        open(work(withBody = true))
        capture("work-summary-sheet.png")
    }

    /* ----------------------------------------------------------- screenshots */

    /** Same relative checks as the other sheet tests: decodable, viewport-sized, not blank. */
    private fun capture(name: String) {
        val file = File("src/test/screenshots/$name")
        captureScreenRoboImage(file)
        assertTrue("截图未生成：${file.path}", file.isFile)
        assertTrue("截图过小：${file.path} ${file.length()} B", file.length() > 8_000)
        val bitmap = BitmapFactory.decodeFile(file.path)
        assertTrue("截图无法解码：${file.path}", bitmap != null)
        val metrics = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics
        assertEquals("截图宽度应为视口宽度", metrics.widthPixels, bitmap!!.width)
        assertEquals("截图高度应为视口高度", metrics.heightPixels, bitmap.height)
        val colours = buildSet {
            for (x in 0 until bitmap.width step 12) {
                for (y in 0 until bitmap.height step 12) add(bitmap.getPixel(x, y))
            }
        }
        assertTrue("截图近似空白（仅 ${colours.size} 种颜色）：${file.path}", colours.size > 20)
    }
}