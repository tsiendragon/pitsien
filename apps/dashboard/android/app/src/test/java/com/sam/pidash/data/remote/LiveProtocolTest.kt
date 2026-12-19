package com.sam.pidash.data.remote

import com.sam.pidash.domain.model.LiveDetail
import com.sam.pidash.domain.model.LiveSummary
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class LiveProtocolTest {
    private fun obj(raw: String) = pidashJson.parseToJsonElement(raw).jsonObject
    private fun detail(vararg entries: String) = LiveDetail(LiveSummary("p", "s", cwd = "/allowed"), entries.map { obj(it) })
    private fun event(sequence: Int, type: String, data: String = "{}", process: String = "p") = obj("""{"type":"event","processInstanceId":"$process","sequence":$sequence,"event":{"type":"$type","data":$data}}""")
    private fun reduce(detail: LiveDetail, sequence: Int, type: String, data: String = "{}") = reduceLiveEvent(detail, event(sequence, type, data))!!

    @Test fun sudoEventsPreserveReasonAndArgumentsUntilClosed() {
        val state = reduce(detail(), 1, "extension_ui", """{"id":"sudo-1","method":"sudo","message":"检查 UID，不修改文件。","command":"[\"/usr/bin/id\",\"-u\"]","host":"fixture","cwd":"/tmp","expiresAt":999999}""")
        assertEquals("sudo", state.pendingUi.single().method)
        assertEquals("检查 UID，不修改文件。", state.pendingUi.single().message)
        assertEquals("[\"/usr/bin/id\",\"-u\"]", state.pendingUi.single().command)
        assertTrue(reduce(state, 2, "extension_ui_closed", """{"id":"sudo-1"}""").pendingUi.isEmpty())
    }

    @Test fun persistedMessagesExposeOnlyRealForkIds() {
        val items = projectLiveTimeline(detail("""{"type":"message","id":"entry-user","message":{"role":"user","content":[{"type":"text","text":"hello"}],"timestamp":1000}}"""))
        assertEquals("hello", items.single().text)
        assertTrue(items.single().forkable)
        assertEquals("entry-user", items.single().entryId)
        val live = reduce(detail(), 1, "message_end", """{"message":{"role":"user","content":"live"}}""")
        assertFalse(projectLiveTimeline(live).single().forkable)
    }
    @Test fun thinkingCountsAndImagesAreNotLost() {
        val items = projectLiveTimeline(detail(
            """{"type":"message","id":"a","message":{"role":"assistant","content":[{"type":"thinking","thinking":"reasoning"},{"type":"text","text":"answer"}]}}""",
            """{"type":"message","id":"u","message":{"role":"user","content":[{"type":"image","mimeType":"image/png","data":"synthetic"}]}}""",
        ))
        assertEquals(1, items[0].thinkingCount)
        assertEquals("answer", items[0].text)
        // Images are real inline parts now, not placeholder prose.
        assertEquals(1, items[1].images.size)
        assertEquals("", items[1].text)
    }
    @Test fun omittedImagesProjectAsLoadablePlaceholders() {
        val items = projectLiveTimeline(detail(
            """{"type":"message","id":"u","piOmitted":{"images":true},"message":{"role":"user","piOmitted":{"images":true},"content":[{"type":"image","mimeType":"image/png","piImageOmitted":true}]}}""",
        ))
        assertEquals(1, items.single().images.size)
        assertEquals("image/png", items.single().images.single().mimeType)
        assertEquals("", items.single().images.single().data)
        assertTrue(items.single().imagesOmitted)
    }
    @Test fun hiddenThinkingBlocksStayAsThinkingSteps() {
        val items = projectLiveTimeline(detail(
            """{"type":"message","id":"a","message":{"role":"assistant","content":[
                 {"type":"thinking","thinking":"","thinkingSignature":"encrypted"},
                 {"type":"toolCall","id":"t","name":"bash","arguments":{"command":"pwd"}}]}}""",
        ))
        assertEquals(2, items.size)
        assertEquals(1, items[0].thinkingCount)
        assertEquals("bash", items[1].toolName)
    }
    @Test fun streamAccumulatesIndexedBlocksUntilAuthoritativeEnd() {
        var state = reduce(detail(), 1, "message_start", """{"messageId":"m","message":{"role":"assistant","content":[{"type":"text","text":"pre"}]}}""")
        state = reduce(state, 2, "message_update", """{"messageId":"m","blockIndex":0,"blockType":"text","delta":"a"}""")
        state = reduce(state, 3, "message_update", """{"messageId":"m","blockIndex":0,"blockType":"text","delta":"b"}""")
        assertEquals(listOf("preab"), projectLiveTimeline(state).map { it.text })
        state = reduce(state, 4, "message_update", """{"messageId":"m","blockIndex":2,"blockType":"toolcall","delta":"{","blockInfo":{"id":"t","name":"read"}}""")
        state = reduce(state, 5, "message_update", """{"messageId":"m","blockIndex":1,"blockType":"thinking","delta":"why"}""")
        state = reduce(state, 6, "message_update", """{"messageId":"m","blockIndex":2,"blockType":"toolcall","delta":"}"}""")
        assertEquals(1, state.entries.size)
        val items = projectLiveTimeline(state)
        assertEquals("preab", items.first().text)
        assertEquals(1, items.first().thinkingCount)
        assertEquals("t", items.last().toolCallId)
        assertEquals("read", items.last().toolName)
        assertEquals("{}", items.last().toolArgs)
        state = reduce(state, 7, "message_end", """{"messageId":"m","message":{"role":"assistant","content":"done"}}""")
        assertEquals(JsonPrimitive("message_end"), state.entries.single().jsonObject["type"])
        assertEquals(listOf("done"), projectLiveTimeline(state).map { it.text })
    }
    @Test fun interleavedDeltasAndEndOnlyAffectTheirOwnMessage() {
        var state = reduce(detail(), 1, "message_update", """{"messageId":"a","blockIndex":0,"blockType":"text","delta":"A"}""")
        state = reduce(state, 2, "message_update", """{"messageId":"b","blockIndex":0,"blockType":"text","delta":"B"}""")
        state = reduce(state, 3, "message_update", """{"messageId":"a","blockIndex":0,"blockType":"text","delta":"2"}""")
        assertEquals(2, state.entries.size)
        assertEquals(listOf("A2", "B"), projectLiveTimeline(state).map { it.text })
        state = reduce(state, 4, "message_end", """{"messageId":"b","message":{"role":"assistant","content":"final B"}}""")
        assertEquals(listOf("A2", "final B"), projectLiveTimeline(state).map { it.text })
    }
    @Test fun deltaContinuesSnapshotStartWithoutDuplicatingToolArguments() {
        val initial = detail("""{"type":"message_start","data":{"message":{"responseId":"m","role":"assistant","usage":{"input":4},"content":[{"type":"toolCall","id":"t","name":"read","arguments":{}}]}}}""")
        val state = reduce(initial, 1, "message_update", """{"messageId":"m","blockIndex":0,"blockType":"toolcall","delta":"{"}""")
        val data = state.entries.single().jsonObject.getValue("data").jsonObject
        assertEquals(obj("""{"input":4}"""), data["usage"])
        val tool = projectLiveTimeline(state).single()
        assertEquals("read", tool.toolName)
        assertEquals("{", tool.toolArgs)
    }
    @Test fun entryCarrierEnablesForkWithoutRenderingNoise() {
        var state = reduce(detail(), 1, "message_end", """{"message":{"role":"user","content":"branch"}}""")
        state = reduce(state, 2, "message_entry", """{"entryId":"real-persisted-id"}""")
        assertEquals(1, state.entries.size)
        assertEquals("real-persisted-id", projectLiveTimeline(state).single().entryId)
        assertTrue(projectLiveTimeline(state).single().forkable)
    }
    @Test fun sequenceGapsRequestResyncAndStaleEventsAreIgnored() {
        val state = reduce(detail(), 1, "agent_start")
        assertNull(reduceLiveEvent(state, event(3, "agent_settled")))
        assertEquals(state, reduceLiveEvent(state, event(1, "agent_settled")))
        assertEquals(state, reduceLiveEvent(state, event(2, "agent_settled", process = "another")))
        assertEquals("running", state.summary.status)
        assertEquals("idle", reduce(state, 2, "agent_settled").summary.status)
    }
    @Test fun telemetryAndUiRequestsDoNotBecomeTranscriptRows() {
        var state = reduce(detail(), 1, "summary_update", """{"status":"running","contextUsage":{"tokens":50,"contextWindow":100,"percent":50}}""")
        assertEquals(50L, state.summary.contextUsage?.tokens)
        assertEquals("running", state.summary.status)
        state = reduce(state, 2, "extension_ui", """{"id":"request","method":"confirm","title":"Approve?"}""")
        assertEquals("request", state.pendingUi.single().id)
        state = reduce(state, 3, "extension_ui_closed", """{"id":"request"}""")
        assertTrue(state.pendingUi.isEmpty())
        assertTrue(projectLiveTimeline(state).isEmpty())
    }
    @Test fun modelNameAndEffortChangesProject() {
        var state = reduce(detail(), 1, "model_select", """{"model":{"provider":"p","id":"m"}}""")
        state = reduce(state, 2, "thinking_level_select", """{"level":"high"}""")
        state = reduce(state, 3, "session_info_changed", """{"name":"New name"}""")
        assertEquals("m", state.summary.model?.id)
        assertEquals("high", state.summary.thinkingLevel)
        assertEquals("New name", state.summary.title)
    }
    @Test fun compactSyncCarriesRedactionMarkersWithoutLeakingSecretProse() {
        val detail = LiveDetail(
            LiveSummary("p", "s", cwd = "/allowed"),
            listOf(
                obj("""{"type":"message","id":"m1","piOmitted":{"args":true},"message":{"role":"assistant","piThinkingCount":2,"content":[{"type":"toolCall","id":"c1","name":"bash","piArgsOmitted":true},{"type":"text","text":"final"}]}}"""),
                obj("""{"type":"message","id":"r1","piOmitted":{"output":true},"message":{"role":"toolResult","toolCallId":"c1","toolName":"bash","content":[]}}"""),
                obj("""{"type":"tool_execution_end","piOmitted":{"args":true,"output":true},"data":{"toolCallId":"c1","toolName":"bash","isError":false}}"""),
            ),
        )
        val items = projectLiveTimeline(detail)
        val message = items.first { it.id == "m1" }
        assertEquals(2, message.thinkingCount)
        assertTrue(message.toolArgsOmitted)
        assertEquals("final", message.text)
        assertTrue(items.any { it.toolCallId == "c1" && it.toolOutputOmitted })
        assertTrue(items.any { it.toolCallId == "c1" && it.toolArgsOmitted })
    }

    @Test fun nestedCompletionProjectsAtItsRealPositionWithMetadataAndTimestamp() {
        val items = projectLiveTimeline(detail(
            """{"type":"message","id":"before","message":{"role":"user","content":"开始","timestamp":1000}}""",
            """{"type":"custom_message","sequence":42,"timestamp":"1970-01-01T00:00:02Z","data":{"customType":"subagent-workbench-completion","content":"完成正文","details":{"workId":"work-a","kind":"workflow","status":"completed","workflowId":"wf-a","sessionId":"session-a","runId":"run-a","output":"正文优先"}}}""",
            """{"type":"message","id":"after","message":{"role":"assistant","content":"结束","timestamp":3000}}""",
        ))

        assertEquals(listOf("user", "completion", "assistant"), items.map { it.role })
        val item = items[1]
        assertEquals("completion-work-a-42", item.id)
        assertEquals("完成正文", item.text)
        assertEquals(2000, item.timestamp)
        assertEquals("done", item.status)
        assertFalse(item.isError)
        assertNull(item.toolName)
        assertNull(item.toolCallId)
        assertFalse(item.forkable)
        assertEquals("work-a", item.completion?.workId)
        assertEquals("workflow", item.completion?.kind)
        assertEquals("completed", item.completion?.status)
        assertEquals("wf-a", item.completion?.workflowId)
        assertEquals("session-a", item.completion?.sessionId)
        assertEquals("run-a", item.completion?.runId)
        assertEquals("完成正文", item.completion?.output)
        assertEquals(item, projectLiveTimeline(detail(
            """{"type":"message","id":"before","message":{"role":"user","content":"开始","timestamp":1000}}""",
            """{"type":"custom_message","sequence":42,"timestamp":"1970-01-01T00:00:02Z","data":{"customType":"subagent-workbench-completion","content":"完成正文","details":{"workId":"work-a","kind":"workflow","status":"completed","workflowId":"wf-a","sessionId":"session-a","runId":"run-a","output":"正文优先"}}}""",
            """{"type":"message","id":"after","message":{"role":"assistant","content":"结束","timestamp":3000}}""",
        ))[1])
    }

    @Test fun legacyCompletionReadsDetailsBodyAndDataMessageTime() {
        val item = projectLiveTimeline(detail(
            """{"type":"custom_message","customType":"subagent-workbench-completion","data":{"message":{"timestamp":4321}},"details":{"workId":"work-old","kind":"agent","status":"failed","result":"工具结果"}}""",
        )).single()
        assertEquals("工具结果", item.text)
        assertEquals("工具结果", item.completion?.output)
        assertEquals(4321, item.timestamp)
        assertFalse(item.isError)
    }

    @Test fun completionWithoutBodyStaysEmptyAndLongBodyUsesSharedPreview() {
        val empty = projectLiveTimeline(detail(
            """{"type":"custom_message","data":{"customType":"subagent-workbench-completion","details":{"workId":"work-empty","status":"completed"}}}""",
        )).single()
        assertEquals("", empty.text)
        assertNull(empty.completion?.output)

        val long = "x".repeat(65_537)
        val item = projectLiveTimeline(detail(
            """{"type":"custom_message","data":{"customType":"subagent-workbench-completion","content":${JsonPrimitive(long)},"details":{"workId":"work-long","status":"completed"}}}""",
        )).single()
        assertEquals("x".repeat(65_536) + "\n（长内容已截断；完整内容请使用 WebUI）", item.text)
        assertEquals(long, item.completion?.output)
    }

    @Test fun completionsWithTheSameWorkIdKeepDistinctStableSourceIds() {
        val input = detail(
            """{"type":"custom_message","data":{"customType":"subagent-workbench-completion","content":"第一次","details":{"workId":"work-a","status":"completed"}}}""",
            """{"type":"custom_message","data":{"customType":"subagent-workbench-completion","content":"第二次","details":{"workId":"work-a","status":"failed"}}}""",
        )
        val first = projectLiveTimeline(input)
        assertEquals(listOf("completion-work-a-entry-0", "completion-work-a-entry-1"), first.map { it.id })
        assertEquals(first.map { it.id }, projectLiveTimeline(input).map { it.id })
        assertNotEquals(first[0].id, first[1].id)
    }

    @Test fun customMessagesAreIgnoredOrAddedWithoutChangingToolsOrMessages() {
        val call = """{"type":"message","id":"call","message":{"role":"assistant","content":[{"type":"text","text":"调用工具"},{"type":"toolCall","id":"tool-1","name":"read","arguments":{"path":"a"}}]}}"""
        val result = """{"type":"message","id":"result","message":{"role":"toolResult","toolCallId":"tool-1","toolName":"read","content":"读取结果"}}"""
        val other = """{"type":"custom_message","data":{"customType":"background-command-completion","content":"不显示","details":{"workId":"work-other","status":"completed"}}}"""
        val completion = """{"type":"custom_message","sequence":9,"data":{"customType":"subagent-workbench-completion","content":"完成","details":{"workId":"work-a","status":"completed"}}}"""
        val items = projectLiveTimeline(detail(call, other, completion, result))

        // The later tool result still replaces its call at the call's original position.
        assertEquals(listOf("call", "tool-call-tool-1", "completion-work-a-9"), items.map { it.id })
        assertEquals(projectLiveTimeline(detail(call, result)), items.filterNot { it.role == "completion" })
        assertEquals("调用工具", items[0].text)
        assertEquals("读取结果", items[1].text)
        assertTrue(items.none { it.text == "不显示" })
    }

    @Test fun pinnedCompletionIsHiddenFromTimelineButFeedsWorkflowState() {
        val state = detail(
            """{"type":"custom_message","pinned":true,"data":{"customType":"subagent-workbench-completion","display":false,"content":"旧结果","details":{"workId":"work-old","kind":"agent","status":"completed"}}}""",
        )
        assertTrue(projectLiveTimeline(state).isEmpty())
        val workflow = subagentWorkflow(state)!!
        assertEquals("completed", workflow.agents.single().status)
        assertTrue(workflow.completions.any { it.workId == "work-old" })
    }

    @Test fun hiddenCompletionEventsSettleWorkAndHiddenContextStaysInvisible() {
        var state = reduce(detail(), 1, "message_end", """{"message":{"role":"toolResult","toolName":"subagent_start","details":{"workId":"work-a","status":"queued"}}}""")
        state = reduce(state, 2, "custom_message", """{"customType":"subagent-workbench-completion","display":false,"content":"真实完成","details":{"workId":"work-a","kind":"agent","status":"completed"}}""")
        state = reduce(state, 3, "message_end", """{"message":{"role":"custom","customType":"goal-context","display":false,"content":"私有上下文"}}""")
        val work = subagentWorkflow(state)!!
        assertFalse(work.isExecuting)
        assertEquals("completed", work.agents.single().status)
        assertEquals("真实完成", projectLiveTimeline(state).single().text)
        assertTrue(projectLiveTimeline(state).none { it.text.contains("私有上下文") })
    }

    @Test fun summaryKeepsTheServerScrubbedGitRemote() {
        val summary = pidashJson.decodeFromString<LiveSummary>(
            """{"processInstanceId":"p","sessionId":"s","cwd":"/work","canonicalCwd":"/work","git":{"root":"/work","branch":"main","remoteUrl":"https://github.com/acme/app.git"}}"""
        )
        assertEquals("https://github.com/acme/app.git", summary.git?.remoteUrl)
        assertEquals("main", summary.git?.branch)
    }

    @Test fun toolProgressUsesOneStableCardAndRetainsArguments() {
        var state = reduce(detail(), 1, "tool_execution_start", """{"toolCallId":"t1","toolName":"read","args":{"path":"fixture"}}""")
        state = reduce(state, 2, "tool_execution_update", """{"toolCallId":"t1","toolName":"read","partialResult":{"content":[{"type":"text","text":"partial"}]}}""")
        assertEquals(1, projectLiveTimeline(state).size)
        // Arguments stay on the step line (`toolArgs`) instead of the output text.
        assertTrue(projectLiveTimeline(state).single().toolArgs.orEmpty().contains("fixture"))
        assertTrue(projectLiveTimeline(state).single().text.contains("partial"))
        state = reduce(state, 3, "tool_execution_update", """{"toolCallId":"t1","partialResult":{"content":[{"type":"text","text":"new preview"}]}}""")
        val update = state.entries.single { it.jsonObject["type"] == JsonPrimitive("tool_execution_update") }
        assertFalse("toolName" in update.jsonObject.getValue("data").jsonObject)
        assertEquals("new preview", projectLiveTimeline(state).single().text)
        state = reduce(state, 4, "tool_execution_end", """{"toolCallId":"t1","toolName":"read","result":{"content":[{"type":"text","text":"failed"}]},"isError":true}""")
        assertEquals(1, projectLiveTimeline(state).size)
        assertEquals("failed", projectLiveTimeline(state).single().text)
        assertTrue(projectLiveTimeline(state).single().isError)
    }
    @Test fun identicalLegitimateUserMessagesArePreserved() {
        var state = reduce(detail(), 1, "message_end", """{"message":{"role":"user","content":"retry"}}""")
        state = reduce(state, 2, "message_end", """{"message":{"role":"user","content":"retry"}}""")
        assertEquals(2, projectLiveTimeline(state).size)
    }
    @Test fun snapshotAndSameFinalAreDeduplicatedByMessageIdentity() {
        val initial = detail("""{"type":"message","id":"entry","message":{"role":"assistant","content":"done","timestamp":1234}}""")
        val state = reduce(initial, 1, "message_end", """{"message":{"role":"assistant","content":"done","timestamp":1234}}""")
        assertEquals(1, projectLiveTimeline(state).size)
    }
    @Test fun distinctPersistedEntriesWithSameTimestampAreNotMerged() {
        val initial = detail("""{"type":"message","id":"first","message":{"role":"user","content":"same","timestamp":1234}}""")
        val state = reduce(initial, 1, "message_end", """{"entryId":"second","message":{"role":"user","content":"same","timestamp":1234}}""")
        assertEquals(2, projectLiveTimeline(state).size)
    }
    @Test fun malformedFramesAndRowsAreSafe() {
        assertEquals(detail(), reduceLiveEvent(detail(), obj("""{"processInstanceId":"p","type":"event","sequence":{}}""")))
        val items = projectLiveTimeline(detail("{}", """{"type":"message","message":{"role":{}}}""", """{"type":"message_end","data":null}"""))
        assertTrue(items.isEmpty())
    }
    @Test fun emptyProviderAndToolFailuresRemainVisible() {
        val items = projectLiveTimeline(detail(
            """{"type":"message","id":"a","message":{"role":"assistant","content":[],"stopReason":"error"}}""",
            """{"type":"message","id":"t","message":{"role":"toolResult","toolName":"read","content":[],"isError":true}}""",
        ))
        assertEquals(2, items.size)
        assertTrue(items.all { it.isError && it.text.isNotBlank() })
    }
    @Test fun persistedToolResultReplacesExecutionPreviewWithoutDuplicateCards() {
        val items = projectLiveTimeline(detail(
            """{"type":"tool_execution_end","data":{"toolCallId":"t","toolName":"read","result":{"content":[{"type":"text","text":"output"}]}}}""",
            """{"type":"message","id":"entry","message":{"role":"toolResult","toolCallId":"t","toolName":"read","content":[{"type":"text","text":"output"}]}}""",
        ))
        assertEquals(1, items.size)
        assertEquals("output", items.single().text)
    }
    @Test fun eventStorageIsBounded() {
        var state = detail()
        for (i in 1..1005) state = reduce(state, i, "message_end", """{"message":{"role":"user","content":"$i"}}""")
        assertEquals(1000, state.entries.size)
        assertEquals(1000, projectLiveTimeline(state).size)
    }
}
