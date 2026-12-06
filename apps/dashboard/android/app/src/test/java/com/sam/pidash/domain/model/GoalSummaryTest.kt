package com.sam.pidash.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoalSummaryTest {
    private fun goal(
        status: String? = "active",
        items: List<String> = listOf("done", "todo", "in_progress"),
        messagesSinceUpdate: Int = 0,
        blockers: List<LiveGoalBlocker> = emptyList(),
    ) = LiveGoalAnchor(
        objective = "ship it",
        status = status,
        progress = LiveGoalProgress(current = null),
        workItems = items.mapIndexed { index, state -> LiveGoalItem("w$index", "item $index", state) },
        blockers = blockers,
        messagesSinceUpdate = messagesSinceUpdate,
    )

    @Test fun countsAndPercentFollowTheWorkItems() {
        val summary = goalSummary(goal())!!
        assertEquals(1, summary.done)
        assertEquals(3, summary.total)
        assertEquals(33, summary.percent)
        assertEquals("进行中", summary.statusLabel)
        assertNull(summary.stale)
    }

    @Test fun statusLabelsMatchTheWebUi() {
        assertEquals("已暂停", goalSummary(goal(status = "paused"))!!.statusLabel)
        assertEquals("已完成", goalSummary(goal(status = "complete"))!!.statusLabel)
        assertEquals("未标注", goalSummary(goal(status = null))!!.statusLabel)
    }

    @Test fun aCompleteGoalWithOpenItemsIsFlagged() {
        val summary = goalSummary(goal(status = "complete"))!!
        assertEquals(GoalStaleness.COMPLETE_WITH_OPEN_ITEMS, summary.stale)
        assertTrue(summary.staleMessage.contains("仍有未完成"))
    }

    @Test fun silenceBeyondTheThresholdIsFlaggedButSilenceBelowIsNot() {
        assertNull(goalSummary(goal(messagesSinceUpdate = GOAL_STALE_MESSAGE_THRESHOLD - 1))!!.stale)
        assertEquals(
            GoalStaleness.NO_RECENT_UPDATE,
            goalSummary(goal(messagesSinceUpdate = GOAL_STALE_MESSAGE_THRESHOLD))!!.stale,
        )
    }

    @Test fun blockersWaitingOnTheUserAreCounted() {
        val summary = goalSummary(
            goal(blockers = listOf(
                LiveGoalBlocker("a", disposition = "needs_user", owner = "user", kind = "user_decision"),
                LiveGoalBlocker("b", disposition = "external_wait"),
            ))
        )!!
        assertEquals(1, summary.needsUser)
        assertEquals("待用户决定", blockerKindLabel("user_decision"))
        assertEquals("用户", blockerOwnerLabel("user"))
        assertEquals("阻塞", blockerKindLabel(null))
    }

    @Test fun glyphsAndLabelsCoverEveryState() {
        assertEquals(listOf("○", "◐", "✓", "!", "⏸"),
            listOf("todo", "in_progress", "done", "blocked", "deferred").map(::workItemGlyph))
        assertEquals("待做", workItemLabel("todo"))
        assertEquals("未标注", workItemLabel(null))
    }

    @Test fun noGoalProducesNoSummary() {
        assertNull(goalSummary(null))
    }

    @Test fun attentionNeedsAUserBlockerOrAStaleAnchor() {
        assertFalse(goalSummary(goal())!!.needsAttention)
        assertTrue(goalSummary(goal(messagesSinceUpdate = GOAL_STALE_MESSAGE_THRESHOLD))!!.needsAttention)
        // A complete anchor that still has open work items is stale by definition.
        assertTrue(goalSummary(goal(status = "complete"))!!.needsAttention)
        assertTrue(
            goalSummary(goal(blockers = listOf(LiveGoalBlocker("a", disposition = "needs_user"))))!!.needsAttention,
        )
        assertFalse(
            goalSummary(goal(blockers = listOf(LiveGoalBlocker("a", disposition = "external_wait"))))!!.needsAttention,
        )
    }

    @Test fun theCompactLabelCarriesTheStateWordAndNeverTheObjective() {
        val active = goalSummary(goal())!!
        assertEquals("目标 · 进行中", goalChipLabel(active, withPending = true))
        assertEquals("目标 · 已暂停", goalChipLabel(goalSummary(goal(status = "paused"))!!, withPending = true))
        // A finished goal whose items are all done is quiet; open items would add 待处理.
        val complete = goalSummary(goal(status = "complete", items = listOf("done", "done")))!!
        assertNull(complete.stale)
        assertEquals("目标 · 已完成", goalChipLabel(complete, withPending = true))
        assertEquals("目标 · 未标注", goalChipLabel(goalSummary(goal(status = null))!!, withPending = true))
        val pending = goalSummary(goal(blockers = listOf(LiveGoalBlocker("a", disposition = "needs_user"))))!!
        assertEquals("目标 · 进行中 · 待处理", goalChipLabel(pending, withPending = true))
        assertEquals("目标 · 进行中", goalChipLabel(pending, withPending = false))
        assertFalse(pending.let { summary -> goalChipLabel(summary, true) }.contains(goal().objective))
    }

    @Test fun theSpokenDescriptionNamesTheStateAndTheReason() {
        val pending = goalSummary(
            goal(blockers = listOf(LiveGoalBlocker("a", disposition = "needs_user")))
        )!!
        val said = goalChipDescription(pending)
        assertTrue(said.contains("目标，进行中"))
        assertTrue(said.contains("1/3 项已完成"))
        assertTrue(said.contains("1 项待你决定"))
        assertTrue(said.contains("打开目标详情"))
        assertTrue(goalChipDescription(goalSummary(goal(messagesSinceUpdate = GOAL_STALE_MESSAGE_THRESHOLD))!!)
            .contains("超过 $GOAL_STALE_MESSAGE_THRESHOLD 条消息未更新"))
        assertFalse(goalChipDescription(goalSummary(goal())!!).contains("待你决定"))
    }
}
