package com.sam.pidash

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.data.remote.LiveSubagentWorkflow
import com.sam.pidash.domain.model.LiveBackgroundSnapshot
import com.sam.pidash.domain.model.LiveBackgroundTask
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.ui.live.ConversationBackgroundTag
import com.sam.pidash.ui.live.ConversationProofJobsTag
import com.sam.pidash.ui.live.ConversationRow
import com.sam.pidash.ui.live.ConversationStatusLineTag
import com.sam.pidash.ui.live.ConversationTail
import com.sam.pidash.ui.live.ConversationTailKey
import com.sam.pidash.ui.live.ConversationTimeline
import com.sam.pidash.ui.live.WorkSummaryKey
import com.sam.pidash.ui.live.WorkSummaryTitle
import com.sam.pidash.ui.live.backgroundSummary
import com.sam.pidash.ui.live.conversationItemCount
import com.sam.pidash.ui.live.conversationStatusLine
import com.sam.pidash.ui.live.groupConversation
import com.sam.pidash.ui.theme.PiDashTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The end of the one continuous conversation (docs/conversation-unified-view-plan.md).
 *
 * Rules enforced here:
 * - the background card exists only for real records: no snapshot → no card, no "unknown";
 * - each lifecycle state is named with its own real count (running / succeeded / failed /
 *   timed_out / cancelled / a newer producer's state), failures first, and never a duration or
 *   an exit code the protocol did not send;
 * - the status line disappears when a running tool summary already says the same thing;
 * - subagent/workflow work has exactly one door (the pinned `WorkSummaryRow`), so the tail does
 *   not repeat it; proof jobs keep their own line;
 * - the appended tail is one list item, and `conversationItemCount` counts exactly the items the
 *   list lays out (including `WorkSummaryKey` and `ConversationTailKey`), so the screen's
 *   `visibleCount` — used by the empty state and the scroll follower — agrees with the list.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class ConversationTailTest {
    @get:Rule val compose = createComposeRule()

    private fun task(id: String, status: String, exit: Int? = null, error: String? = null) =
        LiveBackgroundTask(taskId = id, title = "任务 $id", status = status, exitCode = exit, error = error)

    private fun snapshot(vararg tasks: LiveBackgroundTask) = LiveBackgroundSnapshot(tasks = tasks.toList())

    private fun runningStep(id: String, status: String) = LiveTimelineItem(
        id, "tool", "执行中…", toolName = "bash", toolCallId = "call-$id", status = status,
    )

    private fun messages(vararg texts: String) = texts.mapIndexed { index, text ->
        LiveTimelineItem("m$index", "assistant", text)
    }

    /* --------------------------------------------------------------- background */

    @Test
    fun noRecordMeansNoCardAndNoUnknownPlaceholder() {
        assertNull(backgroundSummary(null))
        // An empty snapshot is the protocol saying "nothing is running", not "unknown".
        assertNull(backgroundSummary(LiveBackgroundSnapshot()))
        assertNull(backgroundSummary(snapshot()))
        // The tail therefore stays empty: nothing to draw, nothing to count.
        assertTrue(ConversationTail(background = backgroundSummary(LiveBackgroundSnapshot())).isEmpty)
    }

    @Test
    fun runningIsCountedAndKeepsTheOneFocusTask() {
        val summary = backgroundSummary(snapshot(task("a", "running"), task("b", "starting")))!!
        assertEquals(2, summary.total)
        // `starting` is a running task, not a separate bucket.
        assertEquals(2, summary.running)
        assertTrue(summary.isRunning)
        assertFalse(summary.hasFailure)
        assertEquals("后台 2 个运行中", summary.headline)
        assertEquals("2 个运行中", summary.label)
        assertEquals("查看后台命令：2 个运行中", summary.actionLabel)
        assertEquals("任务 a", summary.detail)
    }

    @Test
    fun settledStatesKeepTheirOwnWords() {
        val succeeded = backgroundSummary(snapshot(task("a", "succeeded", exit = 0)))!!
        assertEquals("后台 1 个完成", succeeded.headline)
        assertFalse(succeeded.isRunning)
        assertFalse(succeeded.hasFailure)
        assertTrue(succeeded.detail.contains("exit 0"))
        assertEquals("查看输出尾部：1 个完成", succeeded.actionLabel)

        val cancelled = backgroundSummary(snapshot(task("a", "cancelled")))!!
        assertEquals("后台 1 个已取消", cancelled.headline)

        // A newer producer's state is kept as a record, not hidden and not renamed "unknown".
        val other = backgroundSummary(snapshot(task("a", "exited")))!!
        assertEquals("后台 1 个状态待确认", other.headline)
        assertEquals("1 个状态待确认", other.label)
    }

    @Test
    fun failureAndTimeoutOutrankARunningTask() {
        val failed = backgroundSummary(
            snapshot(task("run", "running"), task("bad", "failed", exit = 2, error = "权限不足")),
        )!!
        assertTrue(failed.hasFailure)
        assertEquals("bad", failed.focus.taskId)
        assertEquals("后台 1 个运行中 · 1 个失败", failed.headline)
        assertTrue(failed.detail.contains("exit 2"))
        assertTrue(failed.detail.contains("权限不足"))
        assertEquals("查看后台命令：1 个运行中 · 1 个失败", failed.actionLabel)

        val timedOut = backgroundSummary(snapshot(task("run", "running"), task("slow", "timed_out")))!!
        assertEquals("slow", timedOut.focus.taskId)
        assertTrue(timedOut.hasFailure)
        assertEquals("后台 1 个运行中 · 1 个超时", timedOut.headline)
        assertEquals("查看后台命令：1 个运行中 · 1 个超时", timedOut.actionLabel)

        // Counts never double-count: every task lands in exactly one bucket.
        assertEquals(2, failed.total)
        assertEquals(
            failed.total,
            failed.running + failed.failed + failed.timedOut + failed.cancelled + failed.succeeded + failed.other,
        )
    }

    @Test
    fun focusFallsBackToTheSettledRecordAndDetailStaysSourceable() {
        // Nothing failed, nothing timed out, nothing running: the last real record is the one
        // a reader needs first, and its own fields are the whole detail.
        val summary = backgroundSummary(snapshot(task("first", "succeeded"), task("last", "cancelled")))!!
        assertEquals("last", summary.focus.taskId)
        assertEquals("任务 last", summary.detail)
        // A task without a title is still identified by its real id, never by a placeholder.
        val untitled = backgroundSummary(LiveBackgroundSnapshot(tasks = listOf(LiveBackgroundTask("t-1", status = "succeeded"))))!!
        assertEquals("t-1", untitled.detail)
    }

    /* ------------------------------------------------------------ status line */

    @Test
    fun statusLineStaysHiddenWhileAToolSummaryAlreadySaysIt() {
        assertEquals("正在思考…", conversationStatusLine("正在思考…", runningStepRows = 0))
        assertEquals("正在执行命令：npm test", conversationStatusLine("  正在执行命令：npm test ", runningStepRows = 0))
        // A running tool summary in the transcript says it already.
        assertNull(conversationStatusLine("正在思考…", runningStepRows = 1))
        assertNull(conversationStatusLine("正在思考…", runningStepRows = 2))
        // No text, no line.
        assertNull(conversationStatusLine(null, runningStepRows = 0))
        assertNull(conversationStatusLine("   ", runningStepRows = 0))
    }

    /* ------------------------------------------------------------- tail shape */

    @Test
    fun rowCountCountsExactlyTheRowsTheTailDraws() {
        assertTrue(ConversationTail().isEmpty)
        assertEquals(0, ConversationTail().rowCount)
        assertEquals(1, ConversationTail(statusLine = "正在思考…").rowCount)
        assertEquals(1, ConversationTail(proofJobs = "证明任务 无运行中 · 共 1 个").rowCount)
        // A stale flag alone draws nothing: the card it belongs to is what needs records.
        assertEquals(0, ConversationTail(backgroundStale = true).rowCount)
        assertEquals(
            3,
            ConversationTail(
                statusLine = "正在回复…",
                background = backgroundSummary(snapshot(task("a", "succeeded"))),
                proofJobs = "证明任务 无运行中 · 共 1 个",
            ).rowCount,
        )
    }

    @Test
    fun itemCountMatchesTheListShapeForEveryCombination() {
        val rows = groupConversation(messages("一", "二"))
        val work = LiveSubagentWorkflow(agentsRunning = 1)
        val tail = ConversationTail(background = backgroundSummary(snapshot(task("a", "running"))))
        // Two rows + the pinned work line + the single tail item.
        assertEquals(4, conversationItemCount(rows, work, tail))
        assertEquals(3, conversationItemCount(rows, null, tail))
        assertEquals(3, conversationItemCount(rows, work, ConversationTail()))
        assertEquals(2, conversationItemCount(rows, null, ConversationTail()))
        // A snapshot with nothing to say adds no row either.
        assertEquals(2, conversationItemCount(rows, LiveSubagentWorkflow(), ConversationTail()))
        // The screen's empty state uses this count, so an empty session with work is not "empty".
        assertEquals(1, conversationItemCount(emptyList(), work, ConversationTail()))
        assertEquals(0, conversationItemCount(emptyList(), null, ConversationTail()))
    }

    /* ---------------------------------------------------------------- compose */

    private val conversation = sampleConversation()

    /** One live list the test can push snapshots into, so item counts are read per layout. */
    private class Harness {
        val listState = LazyListState()
        val items = mutableStateOf(sampleConversation())
        val work = mutableStateOf<LiveSubagentWorkflow?>(null)
        val tail = mutableStateOf(ConversationTail())
        var backgroundOpened = 0
        var proofOpened = 0
    }

    private fun harness(): Harness = Harness().also { h ->
        compose.setContent {
            PiDashTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    ConversationTimeline(
                        rows = groupConversation(h.items.value),
                        state = h.listState,
                        contentPadding = PaddingValues(12.dp),
                        work = h.work.value,
                        tail = h.tail.value,
                        onOpenBackground = { h.backgroundOpened++ },
                        onOpenProofJobs = { h.proofOpened++ },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun Harness.push(
        tail: ConversationTail = this.tail.value,
        work: LiveSubagentWorkflow? = this.work.value,
        items: List<LiveTimelineItem> = this.items.value,
    ) {
        this.tail.value = tail
        this.work.value = work
        this.items.value = items
        compose.waitForIdle()
    }

    private fun assertListMatchesVisibleCount(h: Harness) {
        val expected = conversationItemCount(
            groupConversation(h.items.value),
            h.work.value,
            h.tail.value,
        )
        assertEquals(expected, h.listState.layoutInfo.totalItemsCount)
    }

    @Test
    fun backgroundAndProofJobsRowsAppearAtTheEndAndOpenTheirOneDoor() {
        val h = harness()
        h.push(
            tail = ConversationTail(
                background = backgroundSummary(snapshot(task("a", "failed", exit = 1))),
                proofJobs = "证明任务 无运行中 · 共 1 个",
            ),
        )
        compose.onAllNodesWithText("后台 1 个失败").assertCountEquals(1)
        compose.onNodeWithTag(ConversationBackgroundTag).assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        compose.onNodeWithTag(ConversationProofJobsTag).performClick()
        assertEquals(1, h.backgroundOpened)
        assertEquals(1, h.proofOpened)
        assertListMatchesVisibleCount(h)
    }

    @Test
    fun aRunningBackgroundCardSaysWhatTheTapDoes() {
        val h = harness()
        h.push(
            tail = ConversationTail(background = backgroundSummary(snapshot(task("a", "running", exit = null)))),
        )
        compose.onAllNodesWithText("后台 1 个运行中").assertCountEquals(1)
        compose.onAllNodesWithText("输出持续更新").assertCountEquals(1)
        // The button label names the real action for the running state.
        compose.onNodeWithContentDescription("查看后台命令", substring = true).assertIsDisplayed()
    }

    @Test
    fun noBackgroundRecordDrawsNoCard() {
        val h = harness()
        // Empty snapshot → backgroundSummary is null → nothing but the transcript.
        h.push(tail = ConversationTail(background = backgroundSummary(LiveBackgroundSnapshot())))
        compose.onNodeWithTag(ConversationBackgroundTag).assertDoesNotExist()
        compose.onNodeWithTag(ConversationStatusLineTag).assertDoesNotExist()
        compose.onNodeWithTag(ConversationProofJobsTag).assertDoesNotExist()
        assertEquals(2, h.listState.layoutInfo.totalItemsCount)
        assertListMatchesVisibleCount(h)
    }

    @Test
    fun staleBackgroundSaysItIsTheLastSync() {
        val h = harness()
        h.push(
            tail = ConversationTail(
                background = backgroundSummary(snapshot(task("a", "running"))),
                backgroundStale = true,
            ),
        )
        compose.onAllNodesWithText("上次同步 · 只读").assertCountEquals(1)
        // TalkBack hears the same qualifier, so a cached card cannot be mistaken for live.
        compose.onNodeWithContentDescription("上次同步", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("只读", substring = true).assertIsDisplayed()
    }

    @Test
    fun statusLineIsDrawnOnceAndStaysHiddenWhenAToolRunIsRunning() {
        val h = harness()
        h.push(tail = ConversationTail(statusLine = conversationStatusLine("正在思考…", runningStepRows = 0)))
        compose.onAllNodesWithText("正在思考…").assertCountEquals(1)
        compose.onNodeWithTag(ConversationStatusLineTag).assertIsDisplayed()

        // A running tool run already says it: the screen computes zero status rows, so the tail
        // collapses and no duplicate line is drawn under the summary.
        val runningItems = conversation + runningStep("t1", "running")
        val runningStepRows = groupConversation(runningItems).count {
            it is ConversationRow.Tools && it.running > 0
        }
        assertEquals(1, runningStepRows)
        h.push(
            items = runningItems,
            tail = ConversationTail(
                statusLine = conversationStatusLine("正在执行命令：npm test", runningStepRows),
            ),
        )
        compose.onNodeWithTag(ConversationStatusLineTag).assertDoesNotExist()
        compose.onAllNodesWithText("正在执行命令：npm test").assertCountEquals(0)
    }

    @Test
    fun subagentWorkIsOneDoorAndTheTailDoesNotRepeatIt() {
        val h = harness()
        h.push(
            work = LiveSubagentWorkflow(agentsRunning = 1),
            tail = ConversationTail(background = backgroundSummary(snapshot(task("a", "running")))),
        )
        // Exactly one subagent line, exactly one background card.
        compose.onAllNodesWithText(WorkSummaryTitle).assertCountEquals(1)
        compose.onAllNodesWithText("后台 1 个运行中").assertCountEquals(1)
        // 2 rows + pinned work line + 1 tail item, and the screen's visibleCount agrees.
        assertEquals(4, conversationItemCount(groupConversation(conversation), LiveSubagentWorkflow(agentsRunning = 1), h.tail.value))
        assertListMatchesVisibleCount(h)
        // WorkSummaryKey and ConversationTailKey are distinct, so neither row collides.
        assertNotEquals(WorkSummaryKey, ConversationTailKey)
    }

    @Test
    fun itemCountTracksTheListAsTheTailGrowsAndShrinks() {
        val h = harness()
        assertListMatchesVisibleCount(h)
        h.push(tail = ConversationTail(statusLine = "正在回复…"))
        assertEquals(3, h.listState.layoutInfo.totalItemsCount)
        assertListMatchesVisibleCount(h)
        h.push(
            tail = ConversationTail(
                statusLine = "正在回复…",
                background = backgroundSummary(snapshot(task("a", "timed_out"))),
                proofJobs = "证明任务 无运行中 · 共 1 个",
            ),
        )
        assertEquals(3, h.listState.layoutInfo.totalItemsCount)
        assertListMatchesVisibleCount(h)
        // Settling everything empties the tail again: the list returns to the transcript alone.
        h.push(tail = ConversationTail())
        assertEquals(2, h.listState.layoutInfo.totalItemsCount)
        assertListMatchesVisibleCount(h)
    }
}

private fun sampleConversation() = listOf(
    LiveTimelineItem("u", "user", "跑一遍测试"),
    LiveTimelineItem("a", "assistant", "好的，先看构建脚本。"),
)