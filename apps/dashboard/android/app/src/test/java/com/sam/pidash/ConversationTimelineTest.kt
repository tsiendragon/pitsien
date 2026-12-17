package com.sam.pidash

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.sam.pidash.data.remote.LiveSubagentRecord
import com.sam.pidash.data.remote.LiveSubagentWorkflow
import com.sam.pidash.domain.model.LiveWorkCompletion
import com.sam.pidash.data.remote.LiveWorkflowLaunch
import com.sam.pidash.data.remote.LiveWorkflowRecord
import com.sam.pidash.data.remote.LiveWorkflowStage
import com.sam.pidash.data.remote.LiveWorkflowTask
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.ui.common.FailureGlyphTag
import com.sam.pidash.ui.live.AgentRowTag
import com.sam.pidash.ui.live.ConversationHistoryHeader
import com.sam.pidash.ui.live.ConversationScrollAnchor
import com.sam.pidash.ui.live.ConversationHistoryHeaderTag
import com.sam.pidash.ui.live.ConversationListTag
import com.sam.pidash.ui.live.ConversationRow
import com.sam.pidash.ui.live.ConversationTail
import com.sam.pidash.ui.live.ConversationTimeline
import com.sam.pidash.ui.live.ConversationToolSummaryTag
import com.sam.pidash.ui.live.conversationItemKeys
import com.sam.pidash.ui.live.restoredConversationIndex
import com.sam.pidash.ui.live.HistoryCappedNote
import com.sam.pidash.ui.live.HistoryDroppedNote
import com.sam.pidash.ui.live.HistoryLoadLabel
import com.sam.pidash.ui.live.HistoryLoadingLabel
import com.sam.pidash.ui.live.HistoryOfflineLabel
import com.sam.pidash.ui.live.HistoryRetryLabel
import com.sam.pidash.ui.live.conversationItemCount
import com.sam.pidash.ui.live.MessageBodyTag
import com.sam.pidash.ui.live.MessageBubbleTag
import com.sam.pidash.ui.live.MessageContentSheetTag
import com.sam.pidash.ui.live.MessageContentTitle
import com.sam.pidash.ui.live.NativeMessageCard
import com.sam.pidash.ui.live.StepListTag
import com.sam.pidash.ui.live.WorkSummaryTitle
import com.sam.pidash.ui.live.WorkflowDetailSheetTag
import com.sam.pidash.ui.live.WorkflowRowRunningTag
import com.sam.pidash.ui.live.WorkflowRowTag
import com.sam.pidash.ui.live.conversationRowKeys
import com.sam.pidash.ui.live.conversationRowGap
import com.sam.pidash.ui.live.groupConversation
import com.sam.pidash.ui.live.toolArgumentPreview
import com.sam.pidash.ui.live.toolOperationSummary
import com.sam.pidash.ui.live.workflowTimelineStatus
import com.sam.pidash.ui.markdown.charIndexOf
import com.sam.pidash.ui.markdown.tapCharAt
import com.sam.pidash.ui.markdown.textLayoutResult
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
 * The default "活动" view as one continuous conversation (docs/conversation-layout-plan.md).
 *
 * Rules this file enforces:
 * - order is the projection's real order: user bubble → card-less reply → one grey tool
 *   summary, and a run of tool calls is never merged across a message, so two turns cannot
 *   bleed into one block;
 * - the summary carries only sourceable numbers (N steps, failed / running / unknown) and one
 *   real first step, and it opens the existing `StepListSheet` → `StepDetailDialog` and comes
 *   back to the same conversation;
 * - thinking prose is not body text, only the badge;
 * - message actions (copy / quote / annotate / real fork) and long-reply expansion survive.
 *
 * Screenshots use `captureScreenRoboImage` (the whole window), because the step drill-down is a
 * `ModalBottomSheet` in its own window; a root-only capture would miss it.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class ConversationTimelineTest {
    @get:Rule val compose = createComposeRule()

    /* ------------------------------------------------------------- fixtures */

    private fun user(id: String, text: String, forkable: Boolean = true) =
        LiveTimelineItem(id, "user", text, entryId = "entry-$id", forkable = forkable)

    private fun reply(id: String, text: String, thinkingCount: Int = 0) =
        LiveTimelineItem(id, "assistant", text, thinkingCount = thinkingCount)

    private fun thought(id: String) = LiveTimelineItem(id, "assistant", "", thinkingCount = 1)

    private fun step(
        id: String,
        tool: String,
        args: String,
        output: String,
        status: String = "done",
        error: Boolean = false,
        argsOmitted: Boolean = false,
        outputOmitted: Boolean = false,
    ) = LiveTimelineItem(
        id, "tool", output, toolName = tool, toolCallId = "call-$id", toolArgs = args,
        isError = error, status = status,
        toolArgsOmitted = argsOmitted, toolOutputOmitted = outputOmitted,
    )

    /** Two turns, four tool calls, a thinking block and every real step state. */
    private fun conversation() = listOf(
        user("u1", "把持续集成跑一遍"),
        thought("t1"),
        step("s1", "read", """{"path":"/repo/src/ci.ts"}""", "读取完成"),
        step("s2", "bash", """{"command":"npm run typecheck"}""", "ok"),
        reply("a1", "类型检查通过，接着跑测试。"),
        step("s3", "bash", """{"command":"npm test"}""", "1 failed", status = "error", error = true),
        reply("a2", "构建通过，测试有一处失败。"),
        user("u2", "再跑一次"),
        step("s4", "bash", """{"command":"npm test"}""", "执行中…", status = "running"),
    )

    private fun workflow(
        callId: String = "call-wf",
        id: String = "wf-1",
        status: String = "running",
    ) = LiveWorkflowRecord(
        id = id,
        label = "发布检查",
        status = status,
        currentStage = 1,
        stageCount = 2,
        taskTotal = 2,
        taskDone = 1,
        launches = listOf(LiveWorkflowLaunch(callId, "work-wf", id)),
        stages = listOf(
            LiveWorkflowStage("stage-1", "准备", "completed", listOf(
                LiveWorkflowTask("task-1", "检查输入", "completed", "session-1", "run-1"),
            )),
            LiveWorkflowStage("stage-2", "执行", "running", listOf(
                LiveWorkflowTask("task-2", "运行检查", "failed", "session-2", "run-2", "断言失败"),
            )),
        ),
    )

    private fun manySteps(count: Int = 24) = listOf(user("u", "扫一遍仓库")) + (1..count).map { n ->
        step(
            "s$n", if (n % 3 == 0) "read" else "bash",
            if (n % 3 == 0) """{"path":"/repo/src/file$n.kt"}""" else """{"command":"echo step $n"}""",
            "step $n",
            status = when {
                n == count -> "running"
                n % 7 == 0 -> "pending"
                else -> "done"
            },
        )
    }

    private fun compactConversation() = listOf(
        user("u", "继续"),
        step("s1", "bash", "", "执行中…", argsOmitted = true, outputOmitted = true),
        step("s2", "read", "", "", argsOmitted = true, outputOmitted = true),
        reply("a", "已完成。"),
    )

    private fun longReply() = listOf(
        user("u", "写一份长报告"),
        reply("a", (1..60).joinToString("\n") { "第 $it 行结论" }),
    )

    private fun expandDoor() = compose.onNodeWithContentDescription("展开全文，共 60 行")

    private fun fixture(
        items: List<LiveTimelineItem> = conversation(),
        dark: Boolean = false,
        scale: Float = 1f,
        onQuote: (LiveTimelineItem) -> Unit = {},
        onAnnotate: (LiveTimelineItem) -> Unit = {},
        onFork: (String) -> Unit = {},
        onLoadFullDetail: () -> Unit = {},
        openUrl: (String) -> Unit = {},
        openPath: (String) -> Unit = {},
        loading: Boolean = false,
        error: String? = null,
        history: ConversationHistoryHeader? = null,
        /** The same header as live state, for a test that walks several repository states. */
        historyState: MutableState<ConversationHistoryHeader?>? = null,
        /** Reading position of the list; pass one to read the real item count back. */
        listState: LazyListState = LazyListState(),
        onLoadOlder: () -> Unit = {},
    ) {
        val itemsState = mutableStateOf(items)
        setTimelineFixture(itemsState, dark, scale, onQuote, onAnnotate, onFork,
            onLoadFullDetail, openUrl, loading, error, openPath,
            historyState ?: mutableStateOf(history), listState, onLoadOlder)
    }

    /**
     * Same surface, but the timeline list is a live state the test can push snapshots into —
     * that is how a streaming output or an arriving full record reaches the screen.
     */
    private fun setTimelineFixture(
        itemsState: MutableState<List<LiveTimelineItem>>,
        dark: Boolean = false,
        scale: Float = 1f,
        onQuote: (LiveTimelineItem) -> Unit = {},
        onAnnotate: (LiveTimelineItem) -> Unit = {},
        onFork: (String) -> Unit = {},
        onLoadFullDetail: () -> Unit = {},
        openUrl: (String) -> Unit = {},
        loading: Boolean = false,
        error: String? = null,
        openPath: (String) -> Unit = {},
        historyState: MutableState<ConversationHistoryHeader?>? = null,
        // One state for the whole test: the reader's position must survive new snapshots.
        listState: LazyListState = LazyListState(),
        onLoadOlder: () -> Unit = {},
    ) {
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = scale),
            ) {
                PiDashTheme(darkTheme = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        ConversationTimeline(
                            rows = groupConversation(itemsState.value),
                            state = listState,
                            contentPadding = PaddingValues(12.dp),
                            onQuote = onQuote,
                            onAnnotate = onAnnotate,
                            onFork = onFork,
                            onOpenUrl = openUrl,
                            onOpenPath = openPath,
                            onLoadFullDetail = onLoadFullDetail,
                            fullDetailLoading = loading,
                            fullDetailError = error,
                            history = historyState?.value,
                            onLoadOlder = onLoadOlder,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun list() = compose.onNodeWithTag(ConversationListTag)

    private fun scrollTo(matcher: SemanticsMatcher) {
        list().performScrollToNode(matcher)
        compose.waitForIdle()
    }

    private fun userMenu() = compose.onAllNodesWithContentDescription("用户消息操作", substring = true)
        .onFirst()

    private fun clipboard() = ApplicationProvider.getApplicationContext<Context>()
        .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun copied() = clipboard().primaryClip?.getItemAt(0)?.text?.toString()

    @Test
    fun exactWorkflowLaunchReplacesOnlyItsCallAtTheOriginalPosition() {
        val before = step("before", "bash", "", "ok")
        val launch = step("wf", "subagent_workflow", "", "accepted")
        val after = step("after", "read", "", "ok")
        val unrelated = workflow(callId = "call-other", id = "wf-other")
        val rows = groupConversation(listOf(before, launch, after), listOf(workflow(), unrelated))

        assertEquals(
            listOf(ConversationRow.Tools::class.java, ConversationRow.Workflow::class.java, ConversationRow.Tools::class.java),
            rows.map { it.javaClass },
        )
        assertEquals("before", (rows[0] as ConversationRow.Tools).items.single().id)
        assertEquals("wf", (rows[1] as ConversationRow.Workflow).item.id)
        assertEquals("wf-1", (rows[1] as ConversationRow.Workflow).workflow.id)
        assertEquals("after", (rows[2] as ConversationRow.Tools).items.single().id)
        assertEquals(listOf("conv-tools:call-before", "conv-workflow:call-wf", "conv-tools:call-after"), conversationRowKeys(rows))

        // Missing/mismatched call IDs cannot turn the launch into a workflow by list order.
        assertTrue(groupConversation(listOf(launch), listOf(unrelated)).none { it is ConversationRow.Workflow })
        assertTrue(groupConversation(listOf(launch.copy(toolCallId = null)), listOf(workflow())).none { it is ConversationRow.Workflow })
    }

    @Test
    fun onlyAnExactLaunchCallCreatesAnOriginalWorkflowRow() {
        val represented = workflow()
        val unassociated = workflow(callId = "call-none", id = "wf-other").copy(label = "独立流程", launches = emptyList())
        val rows = groupConversation(
            listOf(step("wf", "subagent_workflow", "", "accepted")),
            listOf(represented, unassociated),
        )
        assertEquals("wf-1", rows.filterIsInstance<ConversationRow.Workflow>().single().workflow.id)
        // A published record without its real launch is not guessed into a timeline position.
        assertTrue(groupConversation(conversation(), listOf(represented)).none { it is ConversationRow.Workflow })
    }

    @Test
    fun everyLaunchOfOneWorkflowKeepsItsOwnPosition() {
        val repeated = workflow().copy(launches = listOf(
            LiveWorkflowLaunch("call-wf", "work-first", "wf-1"),
            LiveWorkflowLaunch("call-retry", "work-retry", "wf-1"),
        ))
        val items = listOf(
            step("wf", "subagent_workflow", "", "accepted"),
            step("retry", "subagent_workflow", "", "accepted").copy(toolCallId = "call-retry"),
        )
        val rows = groupConversation(items, listOf(repeated))
        assertEquals(listOf("call-wf", "call-retry"), rows.filterIsInstance<ConversationRow.Workflow>().map { it.launch.toolCallId })
        assertEquals(listOf("work-first", "work-retry"), rows.filterIsInstance<ConversationRow.Workflow>().map { it.launch.workId })
        assertEquals(2, rows.size)
        assertEquals(1, groupConversation(items.take(1), listOf(repeated)).size)
    }

    @Test
    fun repeatedWorkflowLaunchOpensOnlyThatLaunchIdentity() {
        val repeated = workflow().copy(launches = listOf(
            LiveWorkflowLaunch("call-wf", "work-first", "wf-1"),
            LiveWorkflowLaunch("call-retry", "work-retry", "wf-1"),
        ))
        val rows = groupConversation(
            listOf(step("wf", "subagent_workflow", "", "accepted"), step("retry", "subagent_workflow", "", "accepted").copy(toolCallId = "call-retry")),
            listOf(repeated),
        )
        compose.setContent {
            PiDashTheme { ConversationTimeline(rows = rows) }
        }
        compose.onNodeWithContentDescription("调用 call-retry", substring = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(WorkflowDetailSheetTag).assertExists()
        compose.onNodeWithText("调用 call-retry", substring = true).assertExists()
        compose.onNodeWithText("工作 work-retry", substring = true).assertExists()
        compose.onAllNodesWithText("调用 call-wf", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("工作 work-first", substring = true).assertCountEquals(0)
    }

    /* ------------------------------------------------- pure grouping rules */

    @Test
    fun rowsKeepProjectionOrderAndSplitEveryToolRun() {
        val rows = groupConversation(conversation())

        // Thinking before a normal tool is shown with its work run, once; message order stays verbatim.
        assertEquals(
            listOf(
                ConversationRow.Message::class.java,
                ConversationRow.Tools::class.java,
                ConversationRow.Message::class.java,
                ConversationRow.Tools::class.java,
                ConversationRow.Message::class.java,
                ConversationRow.Message::class.java,
                ConversationRow.Tools::class.java,
            ),
            rows.map { it.javaClass },
        )
        val tools = rows.filterIsInstance<ConversationRow.Tools>()
        assertEquals(listOf(2, 1, 1), tools.map { it.items.size })
        assertEquals(listOf("s1", "s3", "s4"), tools.map { it.items.first().id })
        // The one thinking count is carried by the run summary, never repeated as its own row.
        assertEquals(1, (rows[1] as ConversationRow.Tools).thinkingCount)
        assertEquals("conv-tools:s1", rows[1].id)
    }

    @Test
    fun alternatingThinkingAndToolsBecomeOneWorkRow() {
        val rows = groupConversation(listOf(
            thought("t1"),
            step("s1", "read", "", "ok"),
            thought("t2"),
            step("s2", "bash", "", "ok"),
            thought("t3"),
        ))

        val row = rows.single() as ConversationRow.Tools
        assertEquals(listOf("s1", "s2"), row.items.map { it.id })
        assertEquals(3, row.thinkingCount)
        assertEquals(listOf("conv-tools:call-s1"), conversationRowKeys(rows))
    }

    @Test
    fun thinkingStaysInsideMessageBoundariesAndExactRowsKeepTheirPosition() {
        val launch = step("wf", "subagent_workflow", "", "accepted")
        val rows = groupConversation(
            listOf(
                thought("before"),
                step("s1", "read", "", "ok"),
                thought("before-launch"),
                launch,
                thought("after-launch"),
                step("s2", "bash", "", "ok"),
                thought("before-message"),
                reply("message", "reply"),
                thought("next-turn"),
                step("s3", "read", "", "ok"),
                reply("last-message", "done"),
            ),
            workflows = listOf(workflow()),
        )

        assertEquals(
            listOf(
                ConversationRow.Tools::class.java,
                ConversationRow.Workflow::class.java,
                ConversationRow.Tools::class.java,
                ConversationRow.Message::class.java,
                ConversationRow.Tools::class.java,
                ConversationRow.Message::class.java,
            ),
            rows.map { it.javaClass },
        )
        assertEquals(2, (rows[0] as ConversationRow.Tools).thinkingCount)
        assertEquals("call-wf", (rows[1] as ConversationRow.Workflow).item.toolCallId)
        assertEquals(2, (rows[2] as ConversationRow.Tools).thinkingCount)
        assertEquals("message", (rows[3] as ConversationRow.Message).item.id)
        assertEquals(1, (rows[4] as ConversationRow.Tools).thinkingCount)

        val thoughtOnlyBeforeMessage = groupConversation(listOf(thought("solo"), reply("reply", "text")))
        assertTrue(thoughtOnlyBeforeMessage.first() is ConversationRow.Thinking)
        assertEquals("reply", (thoughtOnlyBeforeMessage.last() as ConversationRow.Message).item.id)
    }

    @Test
    fun workGapsAreTightButMessageBoundariesKeepTheirReadingSpace() {
        val first = ConversationRow.Tools(listOf(step("s1", "read", "", "ok")))
        val next = ConversationRow.Tools(listOf(step("s2", "read", "", "ok")))
        val thinking = ConversationRow.Thinking(listOf(thought("t")))
        val message = ConversationRow.Message(reply("m", "reply"))

        assertEquals(4.dp, conversationRowGap(first, next))
        assertEquals(4.dp, conversationRowGap(first, thinking))
        assertEquals(12.dp, conversationRowGap(first, message))
        assertEquals(12.dp, conversationRowGap(message, next))
    }

    @Test
    fun countsAndDigestComeOnlyFromRealFields() {
        val tools = groupConversation(conversation()).filterIsInstance<ConversationRow.Tools>()

        val first = tools[0]
        assertEquals(0, first.failed)
        assertEquals(0, first.running)
        assertTrue(first.allDone)
        // The summary describes the real operation rather than repeating tool metadata.
        assertEquals("读取 /repo/src/ci.ts", first.digest)

        val failed = tools[1]
        assertEquals(1, failed.failed)
        // A failing run shows the failing step, not whatever ran first.
        assertEquals("执行 npm test", failed.digest)
        assertEquals("npm test", toolArgumentPreview(failed.focus))

        val running = tools[2]
        assertEquals(1, running.running)
        assertTrue(!running.allDone)
    }

    @Test
    fun operationSummaryUsesDescriptionThenConservativeToolAndArgumentMappings() {
        assertEquals(
            "从仓库读取配置",
            toolOperationSummary(step("description", "read", """{"description":"从仓库读取配置","path":"/tmp/a"}""", "")),
        )
        assertEquals("执行 npm test --runInBand", toolOperationSummary(step("bash", "bash", """{"command":"npm   test  --runInBand"}""", "")))
        assertEquals("读取 /repo/a.kt", toolOperationSummary(step("read", "read", """{"path":"/repo/a.kt"}""", "")))
        assertEquals("修改 /repo/a.kt", toolOperationSummary(step("edit", "edit", """{"file_path":"/repo/a.kt"}""", "")))
        assertEquals("写入 /repo/a.kt", toolOperationSummary(step("write", "write", """{"path":"/repo/a.kt"}""", "")))
        assertEquals("搜索 TODO", toolOperationSummary(step("search", "search", """{"pattern":"TODO"}""", "")))
        assertEquals("unknown", toolOperationSummary(step("unknown", "unknown", "", "")))
        assertEquals("工具 · 参数按需加载", toolOperationSummary(step("omitted", "工具", "", "", argsOmitted = true)))
    }

    @Test
    fun multiStepDigestFocusesFailureThenRunningOtherwiseFirstStep() {
        val failed = groupConversation(listOf(
            step("first", "read", """{"path":"/first"}""", ""),
            step("later", "edit", """{"path":"/failed"}""", "", status = "error"),
            step("running", "bash", """{"command":"later"}""", "", status = "running"),
        )).filterIsInstance<ConversationRow.Tools>().single()
        assertEquals("修改 /failed", failed.digest)

        val running = groupConversation(listOf(
            step("first", "read", """{"path":"/first"}""", ""),
            step("running", "bash", """{"command":"npm test"}""", "", status = "running"),
        )).filterIsInstance<ConversationRow.Tools>().single()
        assertEquals("执行 npm test", running.digest)

        val first = groupConversation(listOf(
            step("first", "read", """{"path":"/first"}""", ""),
            step("later", "write", """{"path":"/later"}""", ""),
        )).filterIsInstance<ConversationRow.Tools>().single()
        assertEquals("读取 /first", first.digest)
    }

    @Test
    fun aBlankAssistantRowWithoutContentAddsNoEmptyLine() {
        // An assistant row with no text, images, error or thinking is not a row a reader can use.
        val rows = groupConversation(
            listOf(
                user("u", "继续"),
                LiveTimelineItem("blank", "assistant", ""),
                reply("a", "完成。"),
            ),
        )
        assertEquals(listOf("conv-message:u", "conv-message:a"), rows.map { it.id })
    }

    @Test
    fun twoTurnsNeverShareOneToolGroup() {
        // Same tool name on both sides of a reply: one summary per turn, never one merged run.
        val items = listOf(
            user("u1", "第一步"),
            step("s1", "bash", """{"command":"ls"}""", "ok"),
            reply("a1", "第一步完成。"),
            user("u2", "第二步"),
            step("s2", "bash", """{"command":"ls"}""", "ok"),
        )
        val tools = groupConversation(items).filterIsInstance<ConversationRow.Tools>()
        assertEquals(2, tools.size)
        assertEquals(listOf("s1"), tools[0].items.map { it.id })
        assertEquals(listOf("s2"), tools[1].items.map { it.id })
    }

    @Test
    fun failedAgentKeepsItsFailureGlyphAndStatus() {
        val launch = step("agent", "subagent_start", "", "accepted")
        val failed = LiveSubagentRecord(
            "work-failed", "历史失败", "failed", toolCallId = launch.toolCallId,
        )
        compose.setContent {
            PiDashTheme {
                ConversationTimeline(rows = groupConversation(listOf(launch), agents = listOf(failed)))
            }
        }
        compose.onNodeWithTag(AgentRowTag).assertExists()
        compose.onNodeWithText("子 Agent · 失败").assertExists()
        compose.onNodeWithTag(FailureGlyphTag, useUnmergedTree = true).assertExists()
    }

    @Test
    fun workSnapshotsNeverCreateAnAdditionalTailItem() {
        val launch = step("wf", "subagent_workflow", "", "accepted")
        val rows = groupConversation(listOf(launch), listOf(workflow()))
        val listState = LazyListState()
        val tail = mutableStateOf(ConversationTail())
        compose.setContent {
            PiDashTheme {
                Surface(Modifier.fillMaxSize()) {
                    ConversationTimeline(rows = rows, state = listState, tail = tail.value, workStale = true)
                }
            }
        }
        compose.onNodeWithTag(WorkflowRowTag).assertExists()
        compose.onAllNodesWithText(WorkSummaryTitle).assertCountEquals(0)
        assertEquals(rows.size, listState.layoutInfo.totalItemsCount)
        assertEquals(rows.size, conversationItemCount(rows, ConversationTail()))
        // Operation status now belongs to the composer and never adds a conversation item.
        compose.runOnIdle { tail.value = ConversationTail() }
        compose.waitForIdle()
        assertEquals(rows.size, conversationItemCount(rows, ConversationTail()))
        assertEquals(rows.size, listState.layoutInfo.totalItemsCount)
        val backgroundTail = ConversationTail(background = com.sam.pidash.ui.live.backgroundSummary(
            com.sam.pidash.domain.model.LiveBackgroundSnapshot(tasks = listOf(
                com.sam.pidash.domain.model.LiveBackgroundTask("tail-task", status = "running"),
            )),
        ))
        assertEquals(rows.size + 1, conversationItemCount(rows, backgroundTail))
    }

    @Test
    fun workflowRowOpensFocusedStageAndTaskDetail() {
        val launch = step("wf", "subagent_workflow", "", "accepted")
        val rows = groupConversation(listOf(user("u", "发布"), launch, reply("a", "已启动")), listOf(workflow()))
        compose.setContent {
            PiDashTheme {
                Surface(Modifier.fillMaxSize()) {
                    ConversationTimeline(rows = rows)
                }
            }
        }
        compose.onNodeWithTag(WorkflowRowTag).assertIsDisplayed()
        compose.onNodeWithContentDescription("查看工作流详情：发布检查", substring = true).assertExists()
        compose.onAllNodesWithText(WorkSummaryTitle).assertCountEquals(0)
        compose.onAllNodesWithText("subagent_workflow", substring = true).assertCountEquals(0)

        compose.onNodeWithTag(WorkflowRowTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(WorkflowDetailSheetTag).assertExists()
        compose.onNodeWithText("工作流详情").assertExists()
        compose.onNodeWithText("检查输入").assertExists()
        compose.onNodeWithTag(WorkflowDetailSheetTag).performScrollToNode(hasText("运行检查"))
        compose.onNodeWithText("运行检查").assertExists()
        compose.onNodeWithText("失败").assertExists()
        compose.onNodeWithText("会话 session-2 · 运行 run-2").assertExists()
        compose.onNodeWithText("错误：断言失败").assertExists()
        compose.onAllNodesWithText(WorkSummaryTitle).assertCountEquals(0)
    }

    @Test
    fun staleWorkflowRowAndDetailNeverImplyCurrentExecution() {
        val rows = groupConversation(listOf(step("wf", "subagent_workflow", "", "accepted")), listOf(workflow()))
        assertTrue(workflowTimelineStatus(workflow(), stale = true).contains("上次同步"))
        compose.setContent {
            PiDashTheme {
                ConversationTimeline(rows = rows, workStale = true)
            }
        }
        compose.onNodeWithContentDescription("上次同步：运行中（状态可能已变化）", substring = true).assertExists()
        compose.onNodeWithTag(WorkflowRowRunningTag, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag(WorkflowRowTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("上次同步 · 只读：状态可能已经变化；重新连接后自动更新。").assertExists()
        compose.onNodeWithTag(WorkflowDetailSheetTag).assertExists()
    }

    /* ---------------------------------------------------- rendered surface */

    @Test
    fun activityViewReadsAsBubblesProseAndGreySummaries() {
        fixture()

        // User turn: the existing compact bubble.
        compose.onNodeWithText("把持续集成跑一遍").assertIsDisplayed()
        // Assistant turn: card-less Markdown, with none of the activity card's chrome.
        compose.onNodeWithText("类型检查通过，接着跑测试。").assertIsDisplayed()
        compose.onAllNodesWithText("查看详情").assertCountEquals(0)
        compose.onAllNodesWithText("用户请求").assertCountEquals(0)

        // Two tool runs read as two summaries with their own real counts.
        scrollTo(hasText("2 步"))
        compose.onNodeWithText("2 步").assertIsDisplayed()
        val descriptions = compose.onAllNodesWithContentDescription("查看执行步骤", substring = true)
        // Three runs in this fixture: 2-step, 1 failed, 1 running — never merged into one.
        descriptions.assertCountEquals(3)

        // Nothing the protocol cannot source.
        compose.onAllNodesWithText("耗时", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("退出码", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("重新运行", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("子代理", substring = true).assertCountEquals(0)

        capture("conversation-timeline.png")
    }

    @Test
    fun summaryOpensTheStepsAndEachGroupKeepsItsOwnSteps() {
        fixture()
        // The failed run sits in the second turn; its summary must list only that turn's step.
        scrollTo(hasText("1 失败"))
        compose.onNodeWithText("1 失败").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(StepListTag).assertExists()
        compose.onNodeWithText("执行步骤").assertExists()
        compose.onNodeWithContentDescription("查看执行步骤：1 步，执行 npm test，1 失败").assertExists()
        compose.onNodeWithContentDescription("第 1 步", substring = true).assertExists()
        // This run has exactly one step: the other turn's steps did not leak in.
        compose.onAllNodesWithContentDescription("第 2 步", substring = true).assertCountEquals(0)
        capture("conversation-steps-sheet.png")
    }

    @Test
    fun drillDownReturnsToTheSameConversation() {
        fixture()
        scrollTo(hasText("1 失败"))
        compose.onNodeWithText("1 失败").performClick()
        compose.waitForIdle()

        // Level two: the step row opens the existing detail dialog.
        compose.onNodeWithContentDescription("第 1 步", substring = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("步骤详情").assertExists()
        compose.onNodeWithText("执行状态：失败").assertExists()
        compose.onNodeWithText("1 failed").assertExists()
        capture("conversation-step-detail.png")

        // Level one again, one layer at a time.
        compose.onNodeWithText("关闭").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("步骤详情").assertDoesNotExist()
        compose.onNodeWithTag(StepListTag).assertExists()

        compose.onNodeWithContentDescription("关闭步骤列表").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag(StepListTag).assertCountEquals(0)
        // The conversation is untouched: same reply, same summary.
        compose.onNodeWithText("构建通过，测试有一处失败。").assertExists()
        compose.onNodeWithText("1 失败").assertExists()
    }

    @Test
    fun compactSummarySaysWhatIsMissingAndReusesTheOneLoader() {
        var loads = 0
        fixture(items = compactConversation(), onLoadFullDetail = { loads++ })

        compose.onNodeWithText("2 步").performClick()
        compose.waitForIdle()
        // Opening on a compact snapshot asks for the full record once; the sheet keeps the door.
        compose.runOnIdle { assertEquals(1, loads) }
        compose.onNodeWithText("精简同步：命令参数与输出按需加载").assertExists()
        capture("conversation-steps-compact.png")
        compose.onNodeWithText("加载完整记录").performClick()
        compose.runOnIdle { assertEquals(2, loads) }
    }

    @Test
    fun fullDetailLoadingShowsTheScreensFlag() {
        fixture(items = compactConversation(), loading = true)
        compose.onNodeWithText("2 步").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("正在加载完整记录…").assertExists()
        compose.onAllNodesWithText("加载完整记录").assertCountEquals(0)
        capture("conversation-steps-loading.png")
    }

    @Test
    fun fullDetailErrorIsShownVerbatimWithARetry() {
        var loads = 0
        fixture(items = compactConversation(), error = "完整记录加载失败", onLoadFullDetail = { loads++ })
        compose.onNodeWithText("2 步").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("完整记录加载失败").assertExists()
        compose.onNodeWithText("重试加载").performClick()
        compose.runOnIdle { assertTrue(loads >= 1) }
    }

    @Test
    fun messageActionsStayAvailableOnBubblesAndProse() {
        var quoted = 0
        var annotated = 0
        var forked: String? = null
        fixture(
            onQuote = { quoted++ },
            onAnnotate = { annotated++ },
            onFork = { forked = it },
        )

        // User bubble: copy, quote, annotate and the real fork anchor.
        userMenu().performClick()
        compose.onNodeWithText("复制整条消息").assertExists()
        compose.onNodeWithText("引用").performClick()
        compose.runOnIdle { assertEquals(1, quoted) }

        userMenu().performClick()
        compose.onNodeWithText("分叉").performClick()
        compose.runOnIdle { assertEquals("entry-u1", forked) }

        userMenu().performClick()
        compose.onNodeWithText("批注").performClick()
        compose.runOnIdle { assertEquals(1, annotated) }

        // Assistant prose keeps the same actions plus verbatim copy.
        compose.onAllNodesWithContentDescription("回复操作", substring = true).onFirst().performClick()
        compose.onNodeWithText("复制正文").performClick()
        compose.runOnIdle { assertEquals("类型检查通过，接着跑测试。", copied()) }
        compose.onAllNodesWithContentDescription("回复操作", substring = true).onFirst().performClick()
        compose.onNodeWithText("批注").performClick()
        compose.runOnIdle { assertEquals(2, annotated) }
    }

    @Test
    fun longReplyOpensItsFullTextInsteadOfGrowingInPlace() {
        fixture(items = longReply())
        // The clipped preview stops where every other reply stops, and says so plainly.
        compose.onAllNodesWithText("第 60 行结论").assertCountEquals(0)
        scrollTo(hasText("展开全文（60 行）"))
        expandDoor().assertHeightIsAtLeast(48.dp)

        // One tap, no menu: the door sits under the reply itself.
        expandDoor().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("完整回复").assertExists()
        compose.onNodeWithTag(MessageContentSheetTag).assertExists()

        // The last paragraph is really there, reached by scrolling the sheet body.
        compose.onNodeWithTag(MessageContentSheetTag)
            .performScrollToNode(hasText("第 60 行结论", substring = true))
        compose.onNode(hasText("第 60 行结论", substring = true)).assertExists()
        capture("conversation-message-full-text.png")

        compose.onNodeWithContentDescription("关闭$MessageContentTitle").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag(MessageContentSheetTag).assertCountEquals(0)
        // The conversation kept its clipped shape: the door is still the way in.
        scrollTo(hasText("展开全文（60 行）"))
        compose.onAllNodesWithText("第 60 行结论").assertCountEquals(0)
    }

    @Test
    fun omittedCodeBlockLeavesOnlyItsOwnExpandDoor() {
        val code = (1..60).joinToString("\n") { "val line$it = $it" }
        fixture(items = listOf(reply("a", "先看实现：\n```kotlin\n$code\n```")))

        scrollTo(hasText("代码较长，展开全文查看"))
        compose.onAllNodesWithText("展开全文", substring = true).assertCountEquals(1)
        compose.onAllNodesWithText("展开全文（", substring = true).assertCountEquals(0)
        compose.onAllNodesWithContentDescription("展开全文，共", substring = true).assertCountEquals(0)

        // The one remaining door keeps the compact assistant's full-text sheet behavior.
        compose.onNodeWithText("代码较长，展开全文查看").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(MessageContentSheetTag).assertExists()
        compose.onNodeWithTag(MessageContentSheetTag)
            .performScrollToNode(hasText("val line60 = 60", substring = true))
        compose.onNode(hasText("val line60 = 60", substring = true)).assertExists()
    }

    @Test
    fun omittedCodeBlockLeavesOnlyItsOwnExpandDoorOutsideCompactMode() {
        val code = (1..60).joinToString("\n") { "val line$it = $it" }
        compose.setContent {
            PiDashTheme {
                NativeMessageCard(
                    item = reply("a", "先看实现：\n```kotlin\n$code\n```"),
                    onOpenPath = {},
                    onOpenUrl = {},
                )
            }
        }

        compose.onNodeWithText("代码较长，展开全文查看").assertExists()
        compose.onAllNodesWithText("展开全部", substring = true).assertCountEquals(0)
        compose.onNodeWithText("代码较长，展开全文查看").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("收起").assertExists()
        compose.onNodeWithText("val line60 = 60", substring = true).assertExists()
    }

    @Test
    fun theReplyMenuAlsoOpensTheFullText() {
        fixture(items = longReply())
        scrollTo(hasText("展开全文（60 行）"))
        compose.onAllNodesWithContentDescription("回复操作", substring = true).onFirst().performClick()
        // The menu is no longer the only door, but it still points at the same destination.
        compose.onNodeWithText("查看全文（60 行）").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("完整回复").assertExists()
        compose.onNodeWithTag(MessageContentSheetTag).assertExists()
    }

    @Test
    fun aShortReplyHasNoExpandDoor() {
        fixture()
        compose.onNodeWithText("类型检查通过，接着跑测试。").assertExists()
        compose.onAllNodesWithText("展开全文", substring = true).assertCountEquals(0)
        compose.onAllNodesWithContentDescription("展开全文", substring = true).assertCountEquals(0)
    }

    @Test
    fun streamingTextKeepsTheOpenSheetAndItsLastParagraph() {
        val first = listOf(user("u", "写一份长报告"), reply("a", (1..40).joinToString("\n") { "第 $it 行" }))
        val second = listOf(
            user("u", "写一份长报告"),
            reply("a", (1..40).joinToString("\n") { "第 $it 行" } + "\nSTREAM_TAIL"),
        )
        val items = mutableStateOf(first)
        setTimelineFixture(items)

        scrollTo(hasText("展开全文（40 行）"))
        compose.onNodeWithContentDescription("展开全文，共 40 行").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(MessageContentSheetTag).assertExists()

        // The snapshot grows: same item id, one more line of real text.
        compose.runOnIdle { items.value = second }
        compose.waitForIdle()
        // The sheet the reader opened is still open, and it shows the new ending.
        compose.onNodeWithTag(MessageContentSheetTag).assertExists()
        compose.onNodeWithTag(MessageContentSheetTag)
            .performScrollToNode(hasText("STREAM_TAIL", substring = true))
        compose.onNode(hasText("STREAM_TAIL", substring = true)).assertExists()
    }

    @Test
    fun theSheetCopiesTheBodyAndPassesLinksThrough() {
        var opened: String? = null
        var quoted = 0
        // The link sits in the first paragraph on purpose. The sheet scrolls (40 more lines
        // follow), and a test tap lands where the glyph is on screen right now: a link parked
        // below the fold would be hit-tested outside the viewport and prove nothing.
        val text = "见 [文档](https://example.com/doc)\n\n" + (1..40).joinToString("\n") { "第 $it 行" }
        fixture(
            items = listOf(user("u", "写长文"), reply("a", text)),
            onQuote = { quoted++ },
            openUrl = { opened = it },
        )
        scrollTo(hasText("展开全文（42 行）"))
        compose.onNodeWithContentDescription("展开全文，共 42 行").performClick()
        compose.waitForIdle()

        // Copy is verbatim, and only reads the clipboard on an explicit tap.
        compose.onNodeWithText("复制正文").performClick()
        compose.runOnIdle { assertEquals(text, copied()) }

        // The sheet renders through MarkdownBody, so a link is a character range, not a node:
        // tap the real glyph through the layout the renderer hit-tests with, not the paragraph's
        // centre (which is plain prose). This is the sheet's own onOpenUrl wiring.
        // The same paragraph is also on screen in the clipped preview above the sheet, so target
        // the copy that lives inside the sheet's body, not whichever node the matcher hits first.
        val sheetTop = compose.onNodeWithTag(MessageContentSheetTag).fetchSemanticsNode().boundsInRoot.top
        val copies = compose.onAllNodesWithText("见 文档", substring = true)
        val sheetIndex = copies.fetchSemanticsNodes().indexOfFirst { it.boundsInRoot.top >= sheetTop - 1f }
        assertTrue("弹层里没有链接段落", sheetIndex >= 0)
        val body = copies[sheetIndex]
        body.tapCharAt(body.textLayoutResult().charIndexOf("文档"))
        compose.runOnIdle { assertEquals("https://example.com/doc", opened) }

        // Quote keeps working and gives the sheet back first.
        compose.onNodeWithText("引用").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, quoted) }
        compose.onAllNodesWithTag(MessageContentSheetTag).assertCountEquals(0)
    }

    @Test
    fun theExpandDoorKeepsItsTargetAtLargeFont() {
        fixture(items = longReply(), scale = 2f)
        scrollTo(hasText("展开全文", substring = true))
        expandDoor().assertHeightIsAtLeast(48.dp)
        capture("conversation-message-expand-large-font.png")
        expandDoor().performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("关闭$MessageContentTitle").assertHeightIsAtLeast(48.dp)
        capture("conversation-message-full-text-large-font.png")
    }

    @Test
    fun theSheetReadsTheSameInDarkTheme() {
        fixture(items = longReply(), dark = true)
        scrollTo(hasText("展开全文（60 行）"))
        expandDoor().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(MessageContentSheetTag)
            .performScrollToNode(hasText("第 60 行结论", substring = true))
        compose.onNode(hasText("第 60 行结论", substring = true)).assertExists()
        capture("conversation-message-full-text-dark.png")
    }

    @Test
    fun twentyFourStepsReadAsOneSummaryAndOneScrollableSheet() {
        fixture(items = manySteps())
        compose.onNodeWithText("24 步").assertIsDisplayed()
        // One summary line for the whole run, not 24 rows in the conversation.
        compose.onAllNodesWithContentDescription("查看执行步骤", substring = true).assertCountEquals(1)
        // The summary states the real mixed states in words, not by colour alone.
        compose.onNode(
            SemanticsMatcher("摘要同时写出进行中与状态未确认") { node ->
                node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }
                    .orEmpty().any { it.contains("24 步") && it.contains("进行中") && it.contains("状态未确认") }
            },
        ).assertExists()
        capture("conversation-timeline-24-steps.png")

        compose.onNodeWithText("24 步").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("执行步骤").assertExists()
        compose.onNodeWithTag(StepListTag)
            .performScrollToNode(hasContentDescription("第 24 步", substring = true))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("第 24 步", substring = true).assertIsDisplayed()
        capture("conversation-steps-24.png")
    }

    @Test
    fun stepDetailReachesTheScreensFileOpenerWithoutClosingTheSheet() {
        // The timeline is the default view, so its sheet must hand the screen's own openers to the
        // detail dialog — otherwise a step that wrote `docs/foo.html` is dead text (review §1).
        val opened = mutableListOf<String>()
        val urls = mutableListOf<String>()
        fixture(
            items = listOf(
                user("u", "生成一份 HTML 报告"),
                step("s1", "write", """{"path":"docs/foo.html"}""", "wrote docs/foo.html"),
                step("s2", "bash", """{"command":"npm ci"}""", "added 421 packages in 12s"),
            ),
            openPath = { opened += it },
            openUrl = { urls += it },
        )
        compose.onNodeWithText("2 步").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("第 1 步", substring = true).performClick()
        compose.waitForIdle()

        compose.onNodeWithText("步骤详情").assertExists()
        compose.onNodeWithText("打开文件预览：docs/foo.html").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("docs/foo.html"), opened) }
        // Opening a preview must not dismiss the dialog the reader is in.
        compose.onNodeWithText("步骤详情").assertExists()
        compose.onNodeWithTag(StepListTag).assertExists()
        assertTrue("普通步骤不应发出链接", urls.isEmpty())

        // A package-manager log names no target, so it gets no link button. Closing the dialog
        // returns to the list, unchanged.
        compose.onNodeWithText("关闭").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("第 2 步", substring = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("added 421 packages in 12s").assertExists()
        compose.onAllNodesWithText("打开文件预览", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("打开链接", substring = true).assertCountEquals(0)
    }

    /* --------------------------------------------------- streaming + history */

    @Test
    fun sheetsStayOpenWhileTheOpenedRunKeepsStreaming() {
        val items = mutableStateOf(
            listOf(user("u", "跑一遍"), step("s1", "bash", """{"command":"npm test"}""", "执行中…", status = "running")),
        )
        setTimelineFixture(items)
        compose.onNodeWithText("1 步").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(StepListTag).assertExists()

        // The stream grows the same step: more output, then done. Same run, same identity.
        compose.runOnIdle {
            items.value = listOf(
                user("u", "跑一遍"),
                step("s1", "bash", """{"command":"npm test"}""", "1 failed", status = "error", error = true),
            )
        }
        compose.waitForIdle()
        // Still open — and showing the new content, not the snapshot it was opened with.
        compose.onNodeWithTag(StepListTag).assertExists()
        compose.onNodeWithText("执行 npm test").assertExists()
        compose.onNodeWithText("1 失败").assertExists()
        compose.onNodeWithContentDescription("第 1 步", substring = true).assertExists()

        // Also true for a growing run: one more step appended to the same run.
        compose.runOnIdle {
            items.value = listOf(
                user("u", "跑一遍"),
                step("s1", "bash", """{"command":"npm test"}""", "1 failed", status = "error", error = true),
                step("s2", "bash", """{"command":"npm run lint"}""", "lint ok"),
            )
        }
        compose.waitForIdle()
        compose.onNodeWithTag(StepListTag).assertExists()
        compose.onNodeWithText("2 步").assertExists()
        compose.onNodeWithText("1 失败").assertExists()
        compose.onNodeWithContentDescription("第 2 步", substring = true).assertExists()
    }

    @Test
    fun sheetSurvivesTheCompactRecordBeingFilledIn() {
        val items = mutableStateOf(compactConversation())
        setTimelineFixture(items)
        compose.onNodeWithText("2 步").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("精简同步：命令参数与输出按需加载").assertExists()

        // The full record arrives: same two steps, now with real arguments, output and state.
        compose.runOnIdle {
            items.value = listOf(
                user("u", "继续"),
                step("s1", "bash", """{"command":"npm test"}""", "ok"),
                step("s2", "read", """{"path":"/repo/src/a.kt"}""", "读取完成"),
                reply("a", "已完成。"),
            )
        }
        compose.waitForIdle()
        compose.onNodeWithTag(StepListTag).assertExists()
        compose.onAllNodesWithText("精简同步：命令参数与输出按需加载").assertCountEquals(0)
        // The filled-in record is what the open sheet now lists, no reopen needed.
        compose.onNodeWithContentDescription("第 1 步", substring = true).assertExists()
        compose.onNodeWithContentDescription("第 2 步", substring = true).assertExists()
    }

    @Test
    fun sheetClosesOnlyWhenTheOpenedRunIsReallyGone() {
        val items = mutableStateOf(conversation())
        setTimelineFixture(items)
        scrollTo(hasText("1 失败"))
        compose.onNodeWithText("1 失败").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(StepListTag).assertExists()

        // Same conversation, opened run still present after unrelated edits elsewhere.
        compose.runOnIdle {
            items.value = listOf(
                user("u1", "把持续集成跑一遍，顺便看一下日志"),
                thought("t1"),
                step("s1", "read", """{"path":"/repo/src/ci.ts"}""", "读取完成"),
                step("s2", "bash", """{"command":"npm run typecheck"}""", "ok"),
                reply("a1", "类型检查通过，接着跑测试。"),
                step("s3", "bash", """{"command":"npm test"}""", "1 failed", status = "error", error = true),
                reply("a2", "构建通过，测试有一处失败。"),
                user("u2", "再跑一次"),
                step("s4", "bash", """{"command":"npm test"}""", "ok"),
            )
        }
        compose.waitForIdle()
        compose.onNodeWithTag(StepListTag).assertExists()

        // Now the opened run itself is compacted away: the sheet must close, not follow a
        // position to somebody else's steps.
        compose.runOnIdle {
            items.value = listOf(
                user("u2", "再跑一次"),
                step("s4", "bash", """{"command":"npm test"}""", "ok"),
            )
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag(StepListTag).assertCountEquals(0)
        compose.onNodeWithText("1 失败").assertDoesNotExist()
        // The remaining run is untouched and still opens its own steps.
        compose.onNodeWithContentDescription("查看执行步骤：1 步", substring = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(StepListTag).assertExists()
        compose.onNodeWithContentDescription("第 1 步", substring = true).assertExists()
        compose.onAllNodesWithContentDescription("第 2 步", substring = true).assertCountEquals(0)
    }

    @Test
    fun prependedHistoryKeepsKeysAndExpansion() {
        val base = longReply()
        val older = (1..3).map { user("old$it", "更早的第 $it 条") }
        val baseKeys = conversationRowKeys(groupConversation(base))
        val withHistory = conversationRowKeys(groupConversation(older + base))

        // Position-independent identities: prepending only adds keys in front, it never
        // rewrites the keys of rows the reader already has on screen.
        assertEquals(baseKeys, withHistory.drop(older.size))
        assertEquals(withHistory.size, withHistory.toSet().size)

        // Repeated ids (a merged call/result pair, a repeated message id) stay unique without
        // depending on position, and no key is shared by two different rows.
        val repeated = conversationRowKeys(
            groupConversation(
                listOf(
                    reply("same", "一"),
                    step("same", "bash", """{"command":"ls"}""", "a"),
                    reply("same", "二"),
                ),
            ),
        )
        assertEquals(3, repeated.size)
        assertEquals(repeated.size, repeated.toSet().size)

        // And the rendered rows keep their state when older history is prepended.
        val items = mutableStateOf(base)
        setTimelineFixture(items)
        scrollTo(hasText("展开全文（60 行）"))
        expandDoor().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(MessageContentSheetTag)
            .performScrollToNode(hasText("第 60 行结论", substring = true))
        compose.onNode(hasText("第 60 行结论", substring = true)).assertExists()

        compose.runOnIdle { items.value = older + base }
        compose.waitForIdle()
        // Same reply row, same sheet: the prepended history did not reset it.
        compose.onNodeWithTag(MessageContentSheetTag).assertExists()
        compose.onNode(hasText("第 60 行结论", substring = true)).assertExists()
    }

    /* ------------------------------------------------------------- history */

    @Test
    fun historyHeaderAppearsOnlyWhenThereIsSomethingToSay() {
        // Nothing older retained: no row at all, so the reader is not told "all loaded".
        val rows = groupConversation(conversation())
        val listState = LazyListState()
        // One composition: the header is a live state here, like the repository's paging state.
        val history = mutableStateOf<ConversationHistoryHeader?>(ConversationHistoryHeader())
        var loads = 0
        fixture(historyState = history, listState = listState, onLoadOlder = { loads++ })
        compose.onNodeWithTag(ConversationHistoryHeaderTag).assertDoesNotExist()
        compose.onNodeWithText(HistoryLoadLabel).assertDoesNotExist()
        // The list holds exactly the conversation rows: no item is reserved for a hidden header,
        // and no tail item is laid out for this snapshot. Counted as items (the layout's own
        // total), not as semantics leaves: a merged card is one item with many leaves.
        assertEquals(
            conversationItemCount(rows, ConversationTail(), ConversationHistoryHeader()),
            listState.layoutInfo.totalItemsCount,
        )
        assertEquals(rows.size, listState.layoutInfo.totalItemsCount)

        // The server still retains rows and the network is live: the door is there.
        compose.runOnIdle { history.value = ConversationHistoryHeader(hasMore = true) }
        compose.waitForIdle()
        compose.onNodeWithTag(ConversationHistoryHeaderTag).assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText(HistoryLoadLabel).assertIsDisplayed()
        // One more item, the header, and no other change to the rows underneath.
        assertEquals(
            conversationItemCount(rows, ConversationTail(), history.value),
            listState.layoutInfo.totalItemsCount,
        )
        assertEquals(rows.size + 1, listState.layoutInfo.totalItemsCount)
        capture("conversation-history-header.png")

        // Back to nothing to say: the row goes away and takes its item with it.
        compose.runOnIdle { history.value = null }
        compose.waitForIdle()
        compose.onNodeWithTag(ConversationHistoryHeaderTag).assertDoesNotExist()
        assertEquals(rows.size, listState.layoutInfo.totalItemsCount)
    }

    @Test
    fun loadingHeaderShowsASpinnerAndIgnoresTaps() {
        var loads = 0
        fixture(history = ConversationHistoryHeader(hasMore = true, loading = true), onLoadOlder = { loads++ })
        compose.onNodeWithText(HistoryLoadingLabel).assertIsDisplayed()
        // No second request while one is in flight, and no stale retry/door label next to it.
        compose.onNodeWithText(HistoryLoadLabel).assertDoesNotExist()
        compose.onNodeWithTag(ConversationHistoryHeaderTag).performClick()
        compose.runOnIdle { assertEquals(0, loads) }
        capture("conversation-history-loading.png")
    }

    @Test
    fun failedPageShowsTheRealErrorAndOneRetry() {
        var loads = 0
        fixture(
            history = ConversationHistoryHeader(hasMore = true, error = "更早的消息加载失败"),
            onLoadOlder = { loads++ },
        )
        compose.onNodeWithText("更早的消息加载失败").assertIsDisplayed()
        compose.onNodeWithText(HistoryRetryLabel).performClick()
        compose.runOnIdle { assertEquals(1, loads) }
        // Tapping the row itself retries too: it is one door, not two.
        compose.onNodeWithTag(ConversationHistoryHeaderTag).performClick()
        compose.runOnIdle { assertEquals(2, loads) }
        capture("conversation-history-error.png")
    }

    @Test
    fun staleCappedAndDroppedHistoryAreStatedNotHidden() {
        // One composition, three repository states: offline, capped, dropped.
        val history = mutableStateOf<ConversationHistoryHeader?>(null)
        var loads = 0
        fixture(historyState = history, onLoadOlder = { loads++ })
        // Offline: the cache is readable, older rows need the server, and no request is offered.
        compose.runOnIdle { history.value = ConversationHistoryHeader(hasMore = true, offline = true) }
        compose.waitForIdle()
        compose.onNodeWithText(HistoryOfflineLabel).assertIsDisplayed()
        compose.onNodeWithTag(ConversationHistoryHeaderTag).performClick()
        compose.runOnIdle { assertEquals(0, loads) }
        capture("conversation-history-offline.png")

        // The local ceiling was reached: the row says so instead of claiming the start.
        compose.runOnIdle { history.value = ConversationHistoryHeader(capped = true, hasMore = true) }
        compose.waitForIdle()
        compose.onNodeWithText(HistoryCappedNote).assertIsDisplayed()
        compose.onNodeWithTag(ConversationHistoryHeaderTag).performClick()
        compose.runOnIdle { assertEquals(0, loads) }
        capture("conversation-history-capped.png")

        // A resync dropped loaded rows: the transcript is continuous, the history is not.
        compose.runOnIdle { history.value = ConversationHistoryHeader(dropped = true) }
        compose.waitForIdle()
        compose.onNodeWithText(HistoryDroppedNote).assertIsDisplayed()
    }

    @Test
    fun prependingAPageKeepsTheRowUnderTheThumb() {
        // Twenty loaded rows: the reader is at the top of them, where the header and the
        // earliest loaded row are on screen together.
        val base = (1..20).map { user("u$it", "第 $it 条已加载") }
        val older = (1..12).map { user("old$it", "更早的第 $it 条") }
        val items = mutableStateOf(base)
        val history = mutableStateOf<ConversationHistoryHeader?>(ConversationHistoryHeader(hasMore = true))
        setTimelineFixture(items, historyState = history)

        scrollTo(hasTestTag(ConversationHistoryHeaderTag))
        val list = compose.onNodeWithTag(ConversationListTag).fetchSemanticsNode()
        fun offsetOf(text: String) =
            compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top - list.boundsInRoot.top
        val before = offsetOf("第 1 条已加载")

        // The header is the door; the page arrives in front of the rows already loaded.
        compose.onNodeWithTag(ConversationHistoryHeaderTag).performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            items.value = older + base
            history.value = ConversationHistoryHeader(hasMore = true)
        }
        compose.waitForIdle()

        // The same row stays where the reader left it: not pushed a page down, not scrolled to
        // the prepended rows, not thrown back to the newest message.
        val after = offsetOf("第 1 条已加载")
        assertTrue(
            "前插后阅读位置跳了：$before -> $after",
            kotlin.math.abs(after - before) <= 24f,
        )
        compose.onAllNodesWithText("第 20 条已加载").assertCountEquals(0)

        // Recording the anchor is what makes that possible: it names the first visible
        // conversation row with the absolute index it had, so a prepend can be undone exactly.
        // The keys below are the ones this case really builds: one older row in front of the
        // header, so `u1` sits at 1 (header) + 1 (old12) = 2. A real page of 12 lands it at 13;
        // both are the same rule, and the anchor keeps working after the list has been rewritten.
        val oneOlder = listOf("conv-message:old12") + base.map { "conv-message:u${base.indexOf(it) + 1}" }
        assertEquals(
            2,
            restoredConversationIndex(
                ConversationScrollAnchor("conv-message:u1", 1, before.toInt()),
                conversationItemKeys(oneOlder, true, false),
            ),
        )
        // The real page: every older row arrives in front, so the same row moves by 12.
        val wholePage = older.map { "conv-message:${it.id}" } + base.map { "conv-message:u${base.indexOf(it) + 1}" }
        assertEquals(
            13,
            restoredConversationIndex(
                ConversationScrollAnchor("conv-message:u1", 1, before.toInt()),
                conversationItemKeys(wholePage, true, false),
            ),
        )
        // A row that did not move (nothing was prepended) is not restored, so the list keeps
        // whatever position it already has instead of being rewritten.
        assertEquals(
            null,
            restoredConversationIndex(
                ConversationScrollAnchor("conv-message:u1", 1, 0),
                conversationItemKeys(listOf("conv-message:u1", "conv-message:u2"), true, false),
            ),
        )
    }

    @Test
    fun tappingTheHeaderAsksForOnePageAndCountsIt() {
        var loads = 0
        val history = ConversationHistoryHeader(hasMore = true)
        fixture(history = history, onLoadOlder = { loads++ })
        compose.onNodeWithTag(ConversationHistoryHeaderTag).performClick()
        compose.runOnIdle { assertEquals(1, loads) }
        // The row is one item of the list, so the screen's count is one larger than the rows.
        assertEquals(
            groupConversation(conversation()).size + 1,
            conversationItemCount(groupConversation(conversation()), ConversationTail(), history),
        )
        // Without it the count is exactly the rows.
        assertEquals(
            groupConversation(conversation()).size,
            conversationItemCount(groupConversation(conversation()), ConversationTail(), ConversationHistoryHeader()),
        )
    }

    /* --------------------------------------------------------- adaptation */

    /* ------------------------------------------------------- message geometry */

    private fun bubbleBounds() = compose.onAllNodesWithTag(MessageBubbleTag).onLast().getUnclippedBoundsInRoot()

    /**
     * A one-line message must not be padded out to the menu's touch target.
     *
     * The ⋮ has to stay a real 48 dp target, but that is row height, not bubble height: the
     * surface is painted on the text, so a single line of words measures one text line plus its
     * own padding. Before this the background was painted on the whole 48 dp row, which left a
     * blank strip under every short message.
     */
    @Test
    fun aShortUserBubbleIsAsTallAsItsTextNotAsTallAsTheMenuTarget() {
        fixture(items = listOf(user("u1", "再跑一次")))
        scrollTo(hasText("再跑一次"))
        val bubble = bubbleBounds()
        // One 20 sp line (userMessage = 14 sp / 20 sp line height) plus 7 dp padding on each side.
        assertTrue("单行气泡高度应只由正文决定，实际 ${bubble.bottom - bubble.top}", bubble.bottom - bubble.top < 40.dp)
        // ...and the area the reader can tap for the menu is still the full accessible target.
        userMenu().assertHeightIsAtLeast(48.dp)
        // The text is centred in that row, not pushed to its top by a taller neighbour.
        val text = compose.onNodeWithText("再跑一次").getUnclippedBoundsInRoot()
        assertEquals(
            "正文应在气泡里垂直居中",
            0f,
            ((text.top - bubble.top) - (bubble.bottom - text.bottom)).value,
            1.5f,
        )
    }

    /**
     * Assistant prose keeps the whole reading width while the 48 dp menu target floats at its
     * lower-right corner without adding a row: the message height stays the body's own height.
     */
    @Test
    fun replyProseSpansTheFullWidthAndMenuFloatsAtItsCorner() {
        fixture(items = listOf(
            reply("a1", (1..4).joinToString("\n") { "第 $it 词" }),
            step("s1", "bash", "", "完成"),
        ))
        scrollTo(hasText("第 1 词", substring = true))
        val menuNode = compose.onAllNodesWithContentDescription("回复操作", substring = true).onFirst()
        val menu = menuNode.getUnclippedBoundsInRoot()
        val bodyNode = compose.onAllNodesWithTag(MessageBodyTag).onFirst()
        val body = bodyNode.getUnclippedBoundsInRoot()
        val list = list().getUnclippedBoundsInRoot()
        assertEquals("正文应从列表内容左边界开始", (list.left + 12.dp).value, body.left.value, 1f)
        assertEquals("正文应占满列表内容右边界，不得留下 ⋮ 侧栏", (list.right - 12.dp).value, body.right.value, 1f)
        assertEquals("⋮ 的宽度就是它的 48 dp 触控目标", 48f, (menu.right - menu.left).value, 0.5f)
        menuNode.assertHeightIsAtLeast(48.dp)
        assertTrue("⋮ 应叠在正文末尾，而不是另起一行", menu.bottom <= body.bottom + 13.dp)
        assertTrue("⋮ 应覆盖正文最后一行的高度", menu.top < body.bottom - 24.dp)
        assertEquals("⋮ 应在正文右下角", body.right.value, menu.right.value, 1f)

        val lastText = compose.onNodeWithText("第 4 词", substring = true)
        val textBounds = lastText.getUnclippedBoundsInRoot()
        val textLayout = lastText.textLayoutResult()
        val lastCharacter = textLayout.charIndexOf("第 4 词") + "第 4 词".lastIndex
        val lastGlyphRight = textBounds.left +
            with(compose.density) { textLayout.getBoundingBox(lastCharacter).right.toDp() }
        assertTrue(
            "短末行的最后一个字不应被 ⋮ 字形盖住：字形右缘=$lastGlyphRight，字形左缘=${menu.left + 14.dp}",
            lastGlyphRight <= menu.left + 14.dp + 1.dp,
        )

        val tools = compose.onNodeWithTag(ConversationToolSummaryTag).getUnclippedBoundsInRoot()
        assertEquals("消息与工具摘要间仅保留一个消息边界间距", 12f, (tools.top - body.bottom).value, 1f)
    }

    @Test
    fun singleLineReplyStaysOneMenuTargetTall() {
        fixture(items = listOf(reply("short", "短回复")))
        val shortMenu = compose.onNodeWithContentDescription("回复操作").getUnclippedBoundsInRoot()
        val shortBody = compose.onNodeWithTag(MessageBodyTag).getUnclippedBoundsInRoot()
        assertTrue("单行回复的菜单应与正文重叠，而非占用独立的 48dp 行", shortMenu.top < shortBody.bottom)
        assertTrue("单行回复整体高度不应明显超过 48dp", shortMenu.bottom - shortBody.top <= 60.dp)
    }

    @Test
    fun largeFontKeepsEveryTargetAt48dp() {
        fixture(scale = 2f)
        scrollTo(hasText("2 步"))
        // The summary is a single-line button, and grows vertically at larger text scale.
        compose.onNodeWithText("2 步").assertHeightIsAtLeast(48.dp)
        userMenu().assertHeightIsAtLeast(48.dp)
        capture("conversation-timeline-large-font.png")

        // The drill-down still works at 200 % — sheet rows are the same 48 dp buttons.
        compose.onNodeWithText("2 步").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("第 1 步", substring = true).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("第 1 步", substring = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("步骤详情").assertExists()
        capture("conversation-step-detail-large-font.png")
    }

    @Test
    fun darkThemeKeepsTheSameReadingOrder() {
        fixture(dark = true)
        scrollTo(hasText("1 失败"))
        compose.onNodeWithText("1 失败").assertIsDisplayed()
        compose.onNodeWithText("构建通过，测试有一处失败。").assertExists()
        capture("conversation-timeline-dark.png")
    }

    @Test
    @Config(qualifiers = "w600dp-h800dp-xhdpi")
    fun wideLayoutKeepsTheSameReadingOrder() {
        fixture()
        compose.onNodeWithText("把持续集成跑一遍").assertIsDisplayed()
        compose.onNodeWithText("2 步").assertIsDisplayed()
        capture("conversation-timeline-wide.png")
    }

    /* ----------------------------------------------------------- screenshots */

    /**
     * Screen capture, not root capture: the step sheet and the detail dialog live in their own
     * windows, so only the whole window shows the layer the test just opened. Checks stay
     * relative (decodable, viewport-sized, not blank) — no absolute pixel baselines.
     */
    private fun capture(name: String) {
        val file = File("src/test/screenshots/$name")
        captureScreenRoboImage(file)
        assertTrue("截图未生成：${file.path}", file.isFile)
        assertTrue("截图过小：${file.path} ${file.length()} B", file.length() > 8_000)
        val bitmap = android.graphics.BitmapFactory.decodeFile(file.path)
        assertTrue("截图无法解码：${file.path}", bitmap != null)
        val colours = buildSet {
            for (x in 0 until bitmap!!.width step 12) {
                for (y in 0 until bitmap.height step 12) add(bitmap.getPixel(x, y))
            }
        }
        assertTrue("截图近似空白（仅 ${colours.size} 种颜色）：${file.path}", colours.size > 20)
    }
}