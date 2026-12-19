package com.sam.pidash.data.remote

import com.sam.pidash.domain.model.LiveDetail
import com.sam.pidash.domain.model.LiveSummary
import com.sam.pidash.ui.live.liveWorkSummary
import com.sam.pidash.ui.live.workStatusStrip
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Completion records, as the live projector really shapes them.
 *
 * The projector nests a `custom_message` under `data` (`data.customType` / `data.details` /
 * `data.content`), so the reader must look there; an older top-level shape stays readable. A
 * result body is shown only when the record truly carries one, and the `subagent_results` tool
 * result only ever contributes status — never invented text.
 */
class LiveFeaturesCompletionTest {
    private fun detail(vararg entries: String) = LiveDetail(
        summary = LiveSummary(processInstanceId = "p", sessionId = "s", cwd = "/w"),
        entries = entries.map { Json.parseToJsonElement(it) as JsonElement },
    )

    private fun event(feature: String, snapshot: String) =
        """{"type":"live_feature_snapshot","data":{"feature":"$feature","snapshot":$snapshot}}"""

    /** The projection's own shape: everything the completion carries lives under `data`. */
    private fun nested(
        workId: String = "work-a",
        status: String = "completed",
        content: String? = "Subagent agent completed: 核对登录流程 (work-a).",
        kind: String = "agent",
        extra: String = "",
    ) = buildString {
        append("""{"type":"custom_message","data":{"customType":"subagent-workbench-completion"""")
        append(""","display":false""")
        if (content != null) append(""","content":${JsonPrimitive(content)}""")
        append(""","details":{"workId":"$workId","kind":"$kind","status":"$status"""")
        append(""","sessionId":"sess-1","runId":"run-1"""")
        append(extra)
        append("}}}")
    }

    @Test fun nestedCustomMessageIsReadWithItsRealBody() {
        val work = subagentWorkflow(detail(nested()))!!
        val completion = work.completions.single()
        assertEquals("work-a", completion.workId)
        assertEquals("agent", completion.kind)
        assertEquals("completed", completion.status)
        assertEquals("sess-1", completion.sessionId)
        assertEquals("run-1", completion.runId)
        assertNull(completion.workflowId)
        assertEquals("Subagent agent completed: 核对登录流程 (work-a).", completion.output)
        assertTrue(work.hasRecords)
        // The completion record names the job's own status; it does not invent a running agent.
        assertEquals("completed", work.agents.single().status)
        assertFalse(work.isExecuting)
    }

    @Test fun liveCompletionSettlesAnEarlierQueuedLaunchWithoutASnapshot() {
        val start = """{"type":"message_end","data":{"message":{"role":"toolResult","toolName":"subagent_start","details":{"workId":"work-a","status":"queued"}}}}"""
        val work = subagentWorkflow(detail(start, nested()))!!
        assertEquals("completed", work.agents.single().status)
        assertEquals(0, work.agentsRunning)
        assertFalse(work.isExecuting)
        assertFalse(work.hasRunningEvidence)
        assertEquals("work-a", work.completions.single().workId)
        assertNull(workStatusStrip(work, stale = false, sessionRunning = false))

        val roleCustom = """{"type":"message_end","data":{"message":{"role":"custom","customType":"subagent-workbench-completion","display":false,"content":"完成","details":{"workId":"work-a","kind":"agent","status":"completed","workflowId":"wf-1"}}}}"""
        val fromMessageEnd = subagentWorkflow(detail(start, roleCustom))!!
        assertEquals("completed", fromMessageEnd.agents.single().status)
        assertEquals("wf-1", fromMessageEnd.completions.single().workflowId)
        assertFalse(fromMessageEnd.isExecuting)
    }

    @Test fun workflowCompletionOverridesItsEarlierQueuedLaunch() {
        val start = """{"type":"message_end","data":{"message":{"role":"toolResult","toolName":"subagent_workflow","details":{"workId":"work-w","workflowId":"wf-1","status":"queued"}}}}"""
        val work = subagentWorkflow(detail(start, nested(workId = "work-w", kind = "workflow", status = "failed")))!!
        assertEquals("failed", work.workflows.single().status)
        assertEquals(0, work.workflowsActive)
        assertFalse(work.isExecuting)
        assertEquals("failed", work.completions.single().status)
    }

    @Test fun workflowIdFromCompletionDetailsIsRetained() {
        val completion = subagentWorkflow(detail(nested(
            workId = "work-wf",
            kind = "workflow",
            extra = """, "workflowId":"workflow-real" """,
        )))!!.completions.single()
        assertEquals("workflow-real", completion.workflowId)
    }

    @Test fun fallbackFillsWorkflowIdFromLaunchOrWorkId() {
        val launch = """{"type":"message_end","data":{"message":{"role":"toolResult","toolName":"subagent_workflow","details":{"workId":"work-wf","workflowId":"workflow-real","status":"running"}}}}"""
        val launched = subagentWorkflow(detail(launch, nested(workId = "work-wf", kind = "workflow")))!!
        assertEquals("workflow-real", launched.completions.single().workflowId)

        val direct = subagentWorkflow(detail(nested(workId = "work-direct", kind = "workflow")))!!
        assertEquals("work-direct", direct.completions.single().workflowId)

        val agent = subagentWorkflow(detail(launch, nested(workId = "work-wf", kind = "agent")))!!
        assertNull(agent.completions.single().workflowId)

        val results = """{"type":"message_end","data":{"message":{"role":"toolResult","toolName":"subagent_results","details":{"pending":[],"completed":[{"workId":"work-settled","kind":"workflow","status":"completed"}]}}}}"""
        val settled = subagentWorkflow(detail(results))!!
        assertEquals("work-settled", settled.completions.single().workflowId)
    }

    @Test fun legacyTopLevelShapeStaysReadable() {
        val legacy = """{"type":"custom_message","customType":"subagent-workbench-completion","content":"顶层正文","details":{"workId":"work-old","kind":"workflow","status":"failed"}}"""
        val completion = subagentWorkflow(detail(legacy))!!.completions.single()
        assertEquals("work-old", completion.workId)
        assertEquals("workflow", completion.kind)
        assertEquals("failed", completion.status)
        assertEquals("顶层正文", completion.output)
    }

    @Test fun missingBodyStaysNullAndIsNeverInvented() {
        val withoutContent = subagentWorkflow(detail(nested(content = null)))!!.completions.single()
        assertNull(withoutContent.output)
        assertEquals("completed", withoutContent.status)

        val blankContent = subagentWorkflow(detail(nested(content = "   \n ")))!!.completions.single()
        assertNull(blankContent.output)

        // `content` parts are read too, but only when they really hold text.
        val emptyParts = """{"type":"custom_message","data":{"customType":"subagent-workbench-completion","content":[{"type":"text","text":""}],"details":{"workId":"work-parts","status":"completed"}}}"""
        assertNull(subagentWorkflow(detail(emptyParts))!!.completions.single().output)
        val parts = """{"type":"custom_message","data":{"customType":"subagent-workbench-completion","content":[{"type":"text","text":"第一段"},{"type":"text","text":"第二段"}],"details":{"workId":"work-parts","status":"completed"}}}"""
        assertEquals("第一段\n第二段", subagentWorkflow(detail(parts))!!.completions.single().output)
    }

    @Test fun aDifferentCustomTypeOrMissingDetailsIsNotACompletion() {
        val other = """{"type":"custom_message","data":{"customType":"background-command-completion","content":"done","details":{"workId":"work-x","status":"completed"}}}"""
        val noDetails = """{"type":"custom_message","data":{"customType":"subagent-workbench-completion","content":"正文"}}"""
        assertNull(subagentWorkflow(detail(other)))
        assertNull(subagentWorkflow(detail(noDetails)))
    }

    @Test fun subagentRateDoesNotSettleAQueuedLaunch() {
        val start = """{"type":"message_end","data":{"message":{"role":"toolResult","toolName":"subagent_start","details":{"workId":"work-rated","status":"queued"}}}}"""
        val rate = """{"type":"message_end","data":{"message":{"role":"toolResult","toolName":"subagent_rate","details":{"record":{"workId":"work-rated","kind":"agent","status":"completed"}}}}}"""
        val work = subagentWorkflow(detail(start, rate))!!
        assertEquals("queued", work.agents.single().status)
        assertTrue(work.completions.isEmpty())
        assertTrue(work.isExecuting)
    }

    @Test fun latestRecordPerJobWinsAndTheListStaysBounded() {
        val entries = (1..7).map { n -> nested(workId = "work-$n", status = "completed", content = "结果 $n") } +
            nested(workId = "work-7", status = "failed", content = "重跑失败")
        val completions = subagentWorkflow(detail(*entries.toTypedArray()))!!.completions
        assertEquals(LIVE_COMPLETION_LIMIT, completions.size)
        assertEquals(listOf("work-3", "work-4", "work-5", "work-6", "work-7"), completions.map { it.workId })
        // The re-inserted record is the later one, so its status and body win.
        assertEquals("failed", completions.last().status)
        assertEquals("重跑失败", completions.last().output)
    }

    @Test fun settledToolResultRecordsBecomeCompletionsWithoutABody() {
        val results = """{"type":"message_end","data":{"message":{"role":"toolResult","toolName":"subagent_results","details":{"status":"completed","mode":"status",
            "pending":[{"workId":"work-live","kind":"agent","status":"running"}],
            "completed":[{"workId":"work-done","kind":"agent","status":"completed"},{"workId":"work-bad","kind":"agent","status":"failed","failure":{"reason":"boom"}}],
            "missing":[]}}}}"""
        val work = subagentWorkflow(detail(results))!!
        // Only settled records are completions; the running job is still just activity.
        assertEquals(listOf("work-done", "work-bad"), work.completions.map { it.workId })
        assertEquals(listOf("completed", "failed"), work.completions.map { it.status })
        assertEquals(listOf("agent", "agent"), work.completions.map { it.kind })
        work.completions.forEach { assertNull("正文不能编造（${it.workId}）", it.output) }
        assertTrue(work.isExecuting)
        // The failure is real and reported, not guessed.
        assertEquals("failed", work.agents.first { it.id == "work-bad" }.status)
    }

    @Test fun aJobThatMovesBackToRunningDropsItsOldCompletion() {
        val running = """{"type":"message_end","data":{"message":{"role":"toolResult","toolName":"subagent_results","details":{"pending":[],"completed":[]}}}}"""
        // A later snapshot of the same job says it is running again, so the earlier settled
        // record no longer describes it.
        val settled = """{"type":"message_end","data":{"message":{"role":"toolResult","toolName":"subagent_results","details":{"pending":[],"completed":[{"workId":"work-a","kind":"agent","status":"completed"}]}}}}"""
        val again = """{"type":"message_end","data":{"message":{"role":"toolResult","toolName":"subagent_results","details":{"pending":[{"workId":"work-a","kind":"agent","status":"running"}],"completed":[]}}}}"""
        val work = subagentWorkflow(detail(running, settled, again))!!
        assertTrue("重新运行的任务不应保留旧的完成行", work.completions.isEmpty())
        assertEquals("running", work.agents.single().status)
    }

    @Test fun aRetainedSnapshotKeepsCompletionRecordsAndCountsEachJobOnce() {
        // A published snapshot is authoritative for activity, but the durable completion record
        // in the transcript is still attached to it.
        val snapshot = event(
            "subagent-workflow",
            """{"conversations":{"items":[{"id":"work-a","label":"核对登录流程","status":"completed"}]},"workflows":{"items":[]}}""",
        )
        val work = subagentWorkflow(detail(nested(), snapshot))!!
        val completion = work.completions.single()
        assertEquals("work-a", completion.workId)
        assertEquals("核对登录流程", work.labelFor(completion.workId))
        // Listed and completed are the same job here: counted once, not twice.
        assertEquals(1, liveWorkSummary(work).completed)
    }

    @Test fun settledRecordsFromASnapshotOnlyComeFromCompletionRecords() {
        // With a published snapshot the sheet reads the Workbench's own state; a bare
        // `subagent_results` result is not turned into a completion body there.
        val results = """{"type":"message_end","data":{"message":{"role":"toolResult","toolName":"subagent_results","details":{"pending":[],"completed":[{"workId":"work-a","kind":"agent","status":"completed"}]}}}}"""
        val snapshot = event("subagent-workflow", """{"conversations":{"items":[]},"workflows":{"items":[]}}""")
        val work = subagentWorkflow(detail(results, snapshot))!!
        assertTrue(work.completions.isEmpty())
        assertEquals(0, liveWorkSummary(work).completed)
    }

    @Test fun aStaleSnapshotStillReadsTheCompletionRecords() {
        // Nothing active was published, but the transcript already carries the settled records.
        val snapshot = event("subagent-workflow", """{"conversations":{"items":[]},"workflows":{"items":[]}}""")
        val work = subagentWorkflow(detail(nested(), snapshot))!!
        assertTrue(work.agents.isEmpty())
        assertEquals("work-a", work.completions.single().workId)
        assertEquals(1, liveWorkSummary(work).completed)
    }

    @Test fun anExplicitClearDoesNotReviveCompletions() {
        val clear = """{"type":"live_feature_snapshot","data":{"feature":"subagent-workflow"}}"""
        assertNull(subagentWorkflow(detail(nested(), clear)))
    }

    @Test fun completionsAndActivityDoNotDependOnOneAnother() {
        val activity = """{"type":"message_end","data":{"message":{"role":"toolResult","toolName":"subagent_start","details":{"status":"running","workId":"work-live"}}}}"""
        val work = subagentWorkflow(detail(activity, nested()))!!
        assertNotNull(work.agents.singleOrNull { it.id == "work-live" })
        assertEquals(listOf("work-a"), work.completions.map { it.workId })
    }
}