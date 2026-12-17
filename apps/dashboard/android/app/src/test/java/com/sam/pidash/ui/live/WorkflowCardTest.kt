package com.sam.pidash.ui.live

import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.sam.pidash.data.remote.LiveSubagentRecord
import com.sam.pidash.data.remote.LiveWorkflowLaunch
import com.sam.pidash.data.remote.LiveWorkflowRecord
import com.sam.pidash.data.remote.LiveWorkflowStage
import com.sam.pidash.data.remote.LiveWorkflowTask
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.domain.model.LiveWorkCompletion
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

/** Original workflow cards and unanchored completion cards in real transcript positions. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class WorkflowCardTest {
    @get:Rule val compose = createComposeRule()

    private fun message(id: String, text: String) = LiveTimelineItem(id, "assistant", text)

    private fun launch() = LiveTimelineItem(
        id = "launch",
        role = "tool",
        text = "accepted",
        toolName = "subagent_workflow",
        toolCallId = "call-wf",
    )

    private fun completion(
        id: String = "completion-1",
        workId: String = "work-wf",
        kind: String = "workflow",
        status: String = "completed",
        workflowId: String? = "wf-1",
        output: String? = "全部检查通过：lint、类型检查、单元测试。",
    ) = LiveTimelineItem(
        id = id,
        role = "completion",
        text = output.orEmpty(),
        completion = LiveWorkCompletion(workId, kind, status, workflowId, output = output),
    )

    private fun workflow(status: String = "running", stages: List<LiveWorkflowStage>? = null) =
        LiveWorkflowRecord(
            id = "wf-1",
            label = "发布检查",
            status = status,
            currentStage = 1,
            stageCount = 3,
            taskTotal = 12,
            taskDone = 6,
            taskFailed = if (status == "failed") 1 else 0,
            launches = listOf(LiveWorkflowLaunch("call-wf", "work-wf", "wf-1")),
            stages = stages ?: listOf(
                LiveWorkflowStage("s1", "规划", "completed", listOf(
                    LiveWorkflowTask("t1", "读取配置", "completed"),
                    LiveWorkflowTask("t2", "确认范围", "completed"),
                )),
                LiveWorkflowStage("s2", "构建与测试", if (status == "failed") "failed" else "running",
                    (1..7).map { index ->
                        LiveWorkflowTask(
                            "t$index",
                            if (index == 4) "冒烟测试" else "检查 $index",
                            if (status == "failed" && index == 4) "failed" else "completed",
                            error = if (status == "failed" && index == 4) "POST /api/releases 返回 502" else null,
                        )
                    }),
                LiveWorkflowStage("s3", "发布预检", "pending", listOf(
                    LiveWorkflowTask("t8", "预检一", "pending"),
                    LiveWorkflowTask("t9", "预检二", "pending"),
                    LiveWorkflowTask("t10", "预检三", "pending"),
                )),
            ),
        )

    private fun render(
        items: List<LiveTimelineItem>,
        workflows: List<LiveWorkflowRecord> = emptyList(),
        agents: List<LiveSubagentRecord> = emptyList(),
        stale: Boolean = false,
        dark: Boolean = false,
        onOpenCompletion: (LiveWorkCompletion) -> Unit = {},
    ) {
        compose.setContent {
            PiDashTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    ConversationTimeline(
                        rows = groupConversation(items, workflows, agents = agents),
                        contentPadding = PaddingValues(12.dp),
                        workStale = stale,
                        onOpenCompletion = onOpenCompletion,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun largeFontKeepsTheOriginalCardAndCompletionReadable() {
        val items = mutableStateOf(listOf(launch(), completion(), message("after", "完成后")))
        val workflows = mutableStateOf(listOf(workflow()))
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
            ) {
                PiDashTheme {
                    Surface(Modifier.fillMaxSize()) {
                        ConversationTimeline(
                            rows = groupConversation(items.value, workflows.value),
                            contentPadding = PaddingValues(12.dp),
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag(WorkflowRowTag).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("构建与测试").assertExists()
        compose.runOnIdle { workflows.value = listOf(workflow("completed")) }
        compose.waitForIdle()
        compose.onNodeWithText("全部检查通过：lint、类型检查、单元测试。").assertExists()
        compose.onNodeWithText("阶段 2/3 · 任务 6/12 完成").assertExists()
        compose.onAllNodesWithText("构建与测试").assertCountEquals(0)
        compose.onAllNodesWithTag(WorkflowStageProgressTag, useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithTag(WorkflowRowRunningTag, useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithTag(CompletionCardTag).assertCountEquals(0)
    }

    @Test
    fun runningWorkflowShowsRealStagesProgressAndMotion() {
        render(listOf(launch()), listOf(workflow()))
        compose.onNodeWithTag(WorkflowRowTag).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag(WorkflowStageProgressTag, useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(WorkflowRowRunningTag, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("规划").assertExists()
        compose.onNodeWithText("构建与测试").assertExists()
        compose.onNodeWithText("7 项").assertExists()
        compose.onNodeWithText("发布预检").assertExists()
        compose.onAllNodesWithText(WorkOutputMissing).assertCountEquals(0)
        capture("conversation-workflow-running.png")
    }

    @Test
    fun runningWorkflowDarkScreenshot() {
        render(listOf(launch()), listOf(workflow()), dark = true)
        capture("conversation-workflow-running-dark.png")
    }

    @Test
    fun completionIsAbsorbedWithoutADuplicateOrInventedBody() {
        val items = listOf(launch(), completion())
        val rows = groupConversation(items, listOf(workflow("completed")))
        assertEquals(1, rows.size)
        assertEquals("全部检查通过：lint、类型检查、单元测试。",
            (rows.single() as ConversationRow.Workflow).completion?.output)
        render(items, listOf(workflow("completed")))
        compose.onNodeWithText("全部检查通过：lint、类型检查、单元测试。").assertExists()
        compose.onNodeWithText("阶段 2/3 · 任务 6/12 完成").assertExists()
        compose.onAllNodesWithText("构建与测试").assertCountEquals(0)
        compose.onAllNodesWithText("7 项").assertCountEquals(0)
        compose.onAllNodesWithTag(WorkflowStageProgressTag, useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithTag(WorkflowRowRunningTag, useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithTag(CompletionCardTag).assertCountEquals(0)
        capture("conversation-workflow-completed.png")
    }

    @Test
    fun cancelledAndInterruptedWorkflowsRenderTerminalSummaries() {
        val current = mutableStateOf("cancelled")
        compose.setContent {
            PiDashTheme {
                Surface(Modifier.fillMaxSize()) {
                    ConversationTimeline(
                        rows = groupConversation(listOf(launch(), completion()), listOf(workflow(current.value))),
                        contentPadding = PaddingValues(12.dp),
                    )
                }
            }
        }
        listOf("cancelled" to "已取消", "interrupted" to "已中断").forEach { (status, label) ->
            compose.runOnIdle { current.value = status }
            compose.waitForIdle()
            compose.onNodeWithText(label).assertExists()
            compose.onNodeWithText("全部检查通过：lint、类型检查、单元测试。").assertExists()
            compose.onNodeWithText("阶段 2/3 · 任务 6/12 完成").assertExists()
            compose.onAllNodesWithTag(WorkflowStageProgressTag, useUnmergedTree = true).assertCountEquals(0)
            compose.onAllNodesWithTag(WorkflowRowRunningTag, useUnmergedTree = true).assertCountEquals(0)
            compose.onAllNodesWithText("构建与测试").assertCountEquals(0)
            compose.onAllNodesWithText("7 项").assertCountEquals(0)
        }
    }

    @Test
    fun completedWorkflowWithoutABodyInventsNoResult() {
        render(listOf(launch(), completion(output = " \n ")), listOf(workflow("completed")), dark = true)
        compose.onAllNodesWithText(WorkOutputMissing).assertCountEquals(0)
        compose.onNodeWithText("阶段 2/3 · 任务 6/12 完成").assertExists()
        compose.onAllNodesWithText("构建与测试").assertCountEquals(0)
        compose.onAllNodesWithTag(WorkflowStageProgressTag, useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithTag(CompletionCardTag).assertCountEquals(0)
        capture("conversation-workflow-completed-dark.png")
    }

    @Test
    fun failedWorkflowNamesTheRealTaskErrorAndUsesTheFailureGlyph() {
        render(listOf(launch()), listOf(workflow("failed")))
        compose.onNodeWithText("错误：POST /api/releases 返回 502").assertExists()
        // The header and the failed stage each carry the shared failure cross.
        compose.onAllNodesWithTag(FailureGlyphTag, useUnmergedTree = true).assertCountEquals(2)
        compose.onAllNodesWithTag(WorkflowRowRunningTag, useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithContentDescription("查看工作流详情：发布检查", substring = true).assertExists()
        capture("conversation-workflow-failed.png")
    }

    @Test
    fun failedWorkflowDarkScreenshot() {
        render(listOf(launch()), listOf(workflow("failed")), dark = true)
        capture("conversation-workflow-failed-dark.png")
    }

    @Test
    fun staleWorkflowHasNoMotionAndSaysReadOnly() {
        render(listOf(launch()), listOf(workflow()), stale = true)
        compose.onNodeWithTag(WorkflowRowRunningTag, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("上次同步 · 只读").assertExists()
        compose.onAllNodesWithTag(WorkflowRowRunningTag, useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithContentDescription("上次同步：运行中（状态可能已变化）", substring = true).assertExists()
        compose.onNodeWithContentDescription("只读", substring = true).assertExists()
    }

    @Test
    fun moreThanFourStagesReportTheTrueRemainingCount() {
        val stages = (1..6).map { index ->
            LiveWorkflowStage("s$index", "阶段 $index", if (index == 1) "running" else "pending")
        }
        render(listOf(launch()), listOf(workflow(stages = stages).copy(currentStage = 0, stageCount = 6)))
        (1..4).forEach { compose.onNodeWithText("阶段 $it").assertExists() }
        compose.onAllNodesWithText("阶段 5").assertCountEquals(0)
        compose.onAllNodesWithText("阶段 6").assertCountEquals(0)
        compose.onNodeWithText("还有 2 个阶段").assertExists()
    }

    @Test
    fun workflowClickOpensTheExistingReadOnlyDetail() {
        render(listOf(launch()), listOf(workflow()))
        compose.onNodeWithTag(WorkflowRowTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(WorkflowDetailSheetTag).assertExists()
        compose.onNodeWithText("工作流详情").assertExists()
        compose.onNodeWithText("调用 call-wf", substring = true).assertExists()
    }

    @Test
    fun unanchoredCompletionStaysBetweenMessagesAndOpensItsRecord() {
        var opened: LiveWorkCompletion? = null
        val items = listOf(message("before", "完成前"), completion(), message("after", "完成后"))
        val rows = groupConversation(items)
        assertEquals(listOf("conv-message:before", "conv-completion:completion-1", "conv-message:after"),
            conversationRowKeys(rows))
        render(items, onOpenCompletion = { opened = it })
        val before = compose.onNodeWithText("完成前").getUnclippedBoundsInRoot()
        val card = compose.onNodeWithTag(CompletionCardTag).getUnclippedBoundsInRoot()
        val after = compose.onNodeWithText("完成后").getUnclippedBoundsInRoot()
        assertTrue(card.top >= before.bottom)
        assertTrue(after.top >= card.bottom)
        compose.onNodeWithTag(CompletionCardTag).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(rows[1].let { (it as ConversationRow.Completion).completion }, opened)
        compose.onNodeWithText("work-wf").assertExists()
        compose.onNodeWithText("工作流").assertExists()
        capture("conversation-completion-card.png")
    }

    @Test
    fun unanchoredCompletionDarkScreenshot() {
        render(listOf(message("before", "完成前"), completion(), message("after", "完成后")), dark = true)
        capture("conversation-completion-card-dark.png")
    }

    @Test
    fun failedAndEmptyCompletionsStateTheirRealOutcome() {
        render(listOf(completion(status = "failed", output = null, workflowId = null)))
        compose.onNodeWithTag(FailureGlyphTag, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("失败").assertExists()
        compose.onNodeWithText(WorkOutputMissing).assertExists()
        compose.onNodeWithContentDescription("查看工作结果：work-wf，失败", substring = true).assertExists()
    }

    @Test
    fun repeatedWorkflowLaunchesNeverGuessAnAnchorFromWorkflowId() {
        val secondLaunch = launch().copy(id = "launch-2", toolCallId = "call-wf-2")
        val record = workflow("completed").copy(launches = listOf(
            LiveWorkflowLaunch("call-wf", "work-old", "wf-1"),
            LiveWorkflowLaunch("call-wf-2", "work-new", "wf-1"),
        ))
        val items = listOf(
            launch(),
            message("middle", "两次启动之间"),
            secondLaunch,
            completion(workId = "unknown-work", output = "无法锚定的结果"),
            message("after", "真实位置之后"),
        )
        val rows = groupConversation(items, listOf(record))
        assertEquals(listOf(
            "conv-workflow:call-wf", "conv-message:middle", "conv-workflow:call-wf-2",
            "conv-completion:completion-1", "conv-message:after",
        ), conversationRowKeys(rows))
        rows.filterIsInstance<ConversationRow.Workflow>().forEach {
            assertEquals(null, it.completion)
        }
        val standalone = rows.filterIsInstance<ConversationRow.Completion>().single()
        assertEquals("发布检查", standalone.label)
        assertEquals("无法锚定的结果", standalone.completion.output)

        val exactRows = groupConversation(
            listOf(launch(), secondLaunch, completion(workId = "work-new")),
            listOf(record),
        )
        val workflows = exactRows.filterIsInstance<ConversationRow.Workflow>()
        assertEquals(2, workflows.size)
        assertEquals(null, workflows[0].completion)
        assertEquals("work-new", workflows[1].completion?.workId)
        assertEquals(0, exactRows.count { it is ConversationRow.Completion })
    }

    @Test
    fun completedStaleWorkflowHasNoStagesOrMotion() {
        render(listOf(launch(), completion()), listOf(workflow("completed")), stale = true)
        compose.onAllNodesWithTag(WorkflowStageProgressTag, useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithTag(WorkflowRowRunningTag, useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithText("构建与测试").assertCountEquals(0)
        compose.onNodeWithText("阶段 2/3 · 任务 6/12 完成").assertExists()
        compose.onNodeWithText("上次同步 · 只读").assertExists()
    }

    @Test
    fun newestUnanchoredCompletionWinsAtItsOwnPosition() {
        val items = listOf(
            message("before", "前"),
            completion("completion-old", output = "旧结果"),
            message("middle", "中"),
            completion("completion-new", output = "新结果"),
            message("after", "后"),
        )
        val rows = groupConversation(items)
        assertEquals(listOf("before", "middle", "completion-new", "after"), rows.map { it.id.substringAfterLast(':') })
        assertEquals("新结果", (rows[2] as ConversationRow.Completion).completion.output)
        render(items)
        compose.onAllNodesWithTag(CompletionCardTag).assertCountEquals(1)
        compose.onNodeWithText("新结果").assertExists()
        compose.onAllNodesWithText("旧结果").assertCountEquals(0)
    }

    @Test
    fun unrepresentedAgentResultKeepsItsPositionAndPublishedLabel() {
        val items = listOf(message("before", "前"), completion(workId = "agent-1", kind = "agent", workflowId = null))
        val rows = groupConversation(items, agents = listOf(LiveSubagentRecord("agent-1", "代码审查", "completed")))
        assertEquals("代码审查", (rows[1] as ConversationRow.Completion).label)
        render(items, agents = listOf(LiveSubagentRecord("agent-1", "代码审查", "completed")))
        compose.onNodeWithText("代码审查").assertExists()
        compose.onNodeWithText("子 Agent").assertExists()
    }

    @Test
    fun representedAgentAbsorbsItsResultInline() {
        val start = LiveTimelineItem("start", "tool", "accepted", toolName = "subagent_start", toolCallId = "call-agent")
        val items = listOf(start, completion(workId = "agent-1", kind = "agent", workflowId = null))
        val agent = LiveSubagentRecord("agent-1", "代码审查", "completed", toolCallId = "call-agent")
        val rows = groupConversation(items, agents = listOf(agent))
        assertEquals(1, rows.size)
        assertEquals("agent-1", (rows.single() as ConversationRow.Agent).completion?.workId)
        render(items, agents = listOf(agent))
        compose.onNodeWithTag(AgentRowTag).assertIsDisplayed()
        compose.onNodeWithText("全部检查通过：lint、类型检查、单元测试。").assertExists()
        compose.onAllNodesWithTag(CompletionCardTag).assertCountEquals(0)
    }

    @Test
    fun publishedWorkflowWithoutAnAnchorStillResolvesItsLabel() {
        val rows = groupConversation(listOf(completion()), listOf(workflow("completed").copy(launches = emptyList())))
        assertEquals("发布检查", (rows.single() as ConversationRow.Completion).label)
        val byLaunchWork = groupConversation(
            listOf(completion(workflowId = null)),
            listOf(workflow("completed")),
        )
        assertEquals("发布检查", (byLaunchWork.single() as ConversationRow.Completion).label)
    }

    private fun capture(name: String) {
        // Ordinary behaviour tests run without Roborazzi's explicit record/verify task.
        if (System.getProperty("roborazzi.test.record") != "true" &&
            System.getProperty("roborazzi.test.verify") != "true") return
        val file = File("src/test/screenshots/$name")
        captureScreenRoboImage(file)
        assertTrue("截图未生成：${file.path}", file.isFile)
        assertTrue("截图过小：${file.path} ${file.length()} B", file.length() > 8_000)
        val bitmap = BitmapFactory.decodeFile(file.path)
        assertTrue("截图无法解码：${file.path}", bitmap != null)
        val metrics = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics
        assertEquals(metrics.widthPixels, bitmap!!.width)
        assertEquals(metrics.heightPixels, bitmap.height)
        val colours = buildSet {
            for (x in 0 until bitmap.width step 12) {
                for (y in 0 until bitmap.height step 12) add(bitmap.getPixel(x, y))
            }
        }
        assertTrue("截图近似空白：${file.path}", colours.size > 20)
    }
}
