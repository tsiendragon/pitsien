package com.sam.pidash.ui.live

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sam.pidash.data.remote.LiveSubagentRecord
import com.sam.pidash.data.remote.LiveSubagentWorkflow
import com.sam.pidash.data.remote.LiveWorkflowLaunch
import com.sam.pidash.data.remote.LiveWorkflowRecord
import com.sam.pidash.data.remote.liveWorkStatusLabel
import com.sam.pidash.domain.model.LiveBackgroundSnapshot
import com.sam.pidash.domain.model.LiveBackgroundTask
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.domain.model.isDetailThinking
import com.sam.pidash.domain.model.isDetailTool
import com.sam.pidash.domain.model.thinkingLabel
import com.sam.pidash.ui.common.FailureGlyph
import com.sam.pidash.ui.common.PulsingDot
import com.sam.pidash.ui.common.StatusDot
import com.sam.pidash.ui.common.SuccessGlyph
import com.sam.pidash.ui.common.ToolKindIcon
import com.sam.pidash.ui.common.toolKind
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * The one conversation view: user bubbles, card-less replies and one quiet line per tool run.
 *
 * Reading order is the projection's real order (`projectLiveTimeline`), so a message that
 * arrives between two tool calls stays between them instead of being hoisted into a card
 * header. Seven shapes:
 *
 * - a user turn keeps the existing compact bubble,
 * - an assistant turn keeps the existing card-less Markdown body,
 * - a run of tool calls becomes one quiet summary line that opens the existing
 *   [StepListSheet] → [StepDetailDialog] drill-down, with adjacent thinking counts shown once,
 * - exactly associated workflow, background and subagent launches replace their generic tool
 *   rows in place and open their existing read-only details,
 * - the end of the conversation (the agent's own status line, subagent work and the real
 *   background card) is one appended item at the current tail of the transcript.
 *
 * The persistent summary is only for work without an exact timeline row. Represented launches
 * remain visible at their original calls and through the status bar and session menu.
 *
 * Thinking prose is never retained by the protocol, so a thinking-only block collapses to the
 * existing badge. Counts in the summary come from the items themselves; nothing is invented
 * (no duration, exit code or sub-agent body — see docs/session-detail-mock-plan.md §暂不做).
 */
internal sealed interface ConversationRow {
    val id: String

    data class Message(val item: LiveTimelineItem) : ConversationRow {
        override val id: String get() = "conv-message:${item.id}"
        val isUser: Boolean get() = item.role == "user"
    }

    /** Blank assistant text with retained thinking; only the badge survives. */
    data class Thinking(val items: List<LiveTimelineItem>) : ConversationRow {
        override val id: String get() = "conv-thinking:${items.first().id}"
        val count: Int get() = items.sumOf { it.thinkingCount }
    }

    /** One exactly associated workflow launch, replacing its generic tool-call row in place. */
    data class Workflow(
        val item: LiveTimelineItem,
        val workflow: LiveWorkflowRecord,
        val launch: LiveWorkflowLaunch,
    ) : ConversationRow {
        override val id: String get() = "conv-workflow:${item.toolCallId ?: item.id}"
    }

    /** One background launch, exactly associated with its own tool call. */
    data class BackgroundTask(
        val item: LiveTimelineItem,
        val task: LiveBackgroundTask,
    ) : ConversationRow {
        override val id: String get() = "conv-background:${item.toolCallId ?: item.id}"
    }

    /** One accepted subagent start, exactly associated by its result's work ID and call ID. */
    data class Agent(
        val item: LiveTimelineItem,
        val agent: LiveSubagentRecord,
    ) : ConversationRow {
        override val id: String get() = "conv-agent:${item.toolCallId ?: item.id}"
    }

    data class Tools(
        val items: List<LiveTimelineItem>,
        val thinkingCount: Int = 0,
    ) : ConversationRow {
        override val id: String get() = "conv-tools:${items.first().id}"
        val failed: Int get() = items.count { it.isError || it.status == "error" }
        val running: Int get() = items.count { !it.isError && it.status == "running" }
        val unknown: Int get() = items.count { !it.isError && it.status !in setOf("done", "running", "error") }
        val allDone: Boolean get() = failed == 0 && running == 0 && unknown == 0
        /** First failing step, else the first running one, else the first: what a reader needs. */
        val focus: LiveTimelineItem
            get() = items.firstOrNull { it.isError || it.status == "error" }
                ?: items.firstOrNull { it.status == "running" }
                ?: items.first()
        val digest: String
            get() = toolOperationSummary(focus)
    }
}

/**
 * Pure grouping, so order and counts are testable without Compose.
 *
 * A run of consecutive ordinary tool calls is one summary — even a single call, because that is
 * the line a reader taps. Thinking accumulates across those calls and is shown once with the run;
 * exact associated launch rows and messages flush it so neither tools nor thoughts cross them.
 */
internal fun groupConversation(
    items: List<LiveTimelineItem>,
    workflows: List<LiveWorkflowRecord> = emptyList(),
    backgroundTasks: List<LiveBackgroundTask> = emptyList(),
    agents: List<LiveSubagentRecord> = emptyList(),
): List<ConversationRow> {
    val rows = mutableListOf<ConversationRow>()
    val tools = mutableListOf<LiveTimelineItem>()
    val thoughts = mutableListOf<LiveTimelineItem>()
    val workflowsByCall = workflows.flatMap { workflow ->
        workflow.launches.map { launch -> launch.toolCallId to (workflow to launch) }
    }.toMap()
    val backgroundByCall = linkedMapOf<String, LiveBackgroundTask>()
    backgroundTasks.forEach { task ->
        val callId = task.toolCallId?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
        if (!backgroundByCall.containsKey(callId)) backgroundByCall[callId] = task
    }
    val agentsByCall = linkedMapOf<String, LiveSubagentRecord>()
    agents.forEach { agent ->
        val callId = agent.toolCallId?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
        if (!agentsByCall.containsKey(callId)) agentsByCall[callId] = agent
    }
    fun flush() {
        if (tools.isNotEmpty()) {
            rows += ConversationRow.Tools(tools.toList(), thoughts.sumOf { it.thinkingCount })
            tools.clear()
            thoughts.clear()
        } else if (thoughts.isNotEmpty()) {
            rows += ConversationRow.Thinking(thoughts.toList())
            thoughts.clear()
        }
    }
    items.forEach { item ->
        when {
            isDetailTool(item) -> {
                val match = item.toolCallId?.let(workflowsByCall::get)
                val background = item.toolCallId?.let(backgroundByCall::get)
                    ?.takeIf { item.toolName == "background_command_start" }
                val agent = item.toolCallId?.let(agentsByCall::get)
                    ?.takeIf { item.toolName == "subagent_start" }
                when {
                    match != null -> {
                        // The exact launch gets its own row, even between other consecutive tools.
                        // Its position is the projection's original call/result position.
                        flush()
                        rows += ConversationRow.Workflow(item, match.first, match.second)
                    }
                    background != null -> {
                        flush()
                        rows += ConversationRow.BackgroundTask(item, background)
                    }
                    agent != null -> {
                        flush()
                        rows += ConversationRow.Agent(item, agent)
                    }
                    else -> tools += item
                }
            }
            isDetailThinking(item) -> thoughts += item
            // Nothing to draw: a blank assistant row without images, error or thinking would
            // only add an empty line to the conversation.
            item.role == "assistant" && item.text.isBlank() && item.images.isEmpty() &&
                !item.isError && item.thinkingCount == 0 -> Unit
            else -> {
                flush()
                rows += ConversationRow.Message(item)
            }
        }
    }
    flush()
    return rows
}

/**
 * Removes exactly associated workflows and their completions; other work remains untouched.
 * The bottom summary additionally applies [workWithoutWorkflows] and agent-row filtering.
 */
internal fun workOutsideTimeline(
    work: LiveSubagentWorkflow?,
    rows: List<ConversationRow>,
): LiveSubagentWorkflow? {
    if (work == null) return null
    val represented = rows.filterIsInstance<ConversationRow.Workflow>()
    if (represented.isEmpty()) return work
    // One workflow can have several exact launches. It is represented only when every launch
    // is present; a partial/truncated transcript must not hide the rest in the bottom summary.
    val fullyRepresented = work.workflows.filter { workflow ->
        workflow.launches.isNotEmpty() && workflow.launches.all { launch ->
            represented.any { it.workflow.id == workflow.id && it.launch == launch }
        }
    }
    val representedIds = fullyRepresented.mapTo(HashSet<String>()) { it.id }
    val workIds = fullyRepresented.flatMapTo(HashSet<String>()) { workflow ->
        workflow.launches.mapNotNull { launch -> launch.workId }
    }
    val workflows = work.workflows.filter { it.id !in representedIds }
    return work.copy(
        workflows = workflows,
        workflowsTotal = workflows.size,
        workflowsActive = workflows.count { it.isActive },
        workflowsFailed = workflows.count { it.hasFailed },
        workflowsPaused = workflows.count { it.isPaused },
        completions = work.completions.filter { it.workId !in workIds },
    )
}

/** Workflow records never keep the bottom summary alive, represented or not. */
internal fun workWithoutWorkflows(work: LiveSubagentWorkflow?): LiveSubagentWorkflow? =
    work?.copy(
        workflows = emptyList(),
        workflowsTotal = 0,
        workflowsActive = 0,
        workflowsFailed = 0,
        workflowsPaused = 0,
        completions = work.completions.filter { it.kind != "workflow" },
    )

/**
 * The bottom summary's work projection: represented agents and workflows never keep it alive.
 *
 * Workflow and agent IDs are removed together with their completion records. Status bar and
 * session menu still read the original snapshot, so this only removes duplicate tail surfaces.
 */
internal fun workOutsideTimelineRows(work: LiveSubagentWorkflow?, rows: List<ConversationRow>): LiveSubagentWorkflow? {
    val withoutWorkflows = workWithoutWorkflows(workOutsideTimeline(work, rows))
    if (withoutWorkflows == null) return null
    val represented = rows.filterIsInstance<ConversationRow.Agent>().mapTo(HashSet()) { it.agent.id }
    if (represented.isEmpty()) return withoutWorkflows
    return withoutWorkflows.copy(
        agents = withoutWorkflows.agents.filter { it.id !in represented },
        agentsTotal = withoutWorkflows.agents.count { it.id !in represented },
        agentsRunning = withoutWorkflows.agents.count { it.id !in represented && it.isActive },
        agentsAttention = withoutWorkflows.agents.count { it.id !in represented && it.hasAttention },
        completions = withoutWorkflows.completions.filter { it.workId !in represented },
    )
}

/** Background tasks that have no exact timeline row remain visible in the one tail card. */
internal fun backgroundOutsideTimeline(
    snapshot: LiveBackgroundSnapshot?,
    rows: List<ConversationRow>,
): LiveBackgroundSnapshot? {
    if (snapshot == null) return null
    val represented = rows.filterIsInstance<ConversationRow.BackgroundTask>()
        .mapTo(HashSet()) { it.task.taskId }
    if (represented.isEmpty()) return snapshot
    return snapshot.copy(tasks = snapshot.tasks.filter { it.taskId !in represented })
}

/** Tag on the timeline list so tests can read it like a reader would. */
internal const val ConversationListTag = "conversation-timeline"
internal const val ConversationToolSummaryTag = "conversation-tool-summary"

/**
 * Tag on the conversation's work summary line, so the tail order can be read by a test.
 *
 * The work line lives inside the appended tail item (after the transcript, next to the agent's
 * status line), not pinned above it: in a long conversation a header sits a thousand rows away
 * from where the reader is. It carries no key of its own anymore — there is one tail key.
 */
internal const val WorkSummaryRowTag = "work-summary-row"

/**
 * Tag on the summary line's breathing dot, so a test can assert the motion exists without
 * looking at colour: the state is written beside it in words, and this only marks "running".
 */
internal const val WorkSummaryRunningTag = "work-summary-running"

/**
 * Identity of one tool step: its call id, else the projected row id. Nothing that changes while
 * the call is still running (arguments, output, status, omitted flags) takes part.
 */
private fun stepKeyOf(item: LiveTimelineItem): String =
    item.toolCallId?.takeIf { it.isNotBlank() } ?: item.id.ifBlank { "step" }

/**
 * `LazyColumn` keys for the whole conversation: unique, and derived only from stable identities.
 *
 * A tool run is anchored on its first step, so streaming output, a late full record or one more
 * step in the same run keeps the same key — the reader's sheet stays open and the new content is
 * shown. Prepending older history (`takeLast(1000)` backfill) leaves every later row's key
 * untouched, so row state (reply expansion, menus) and the scroll anchor survive instead of
 * being reset by an index prefix.
 *
 * The projection can repeat an id (a merged tool call/result pair, a repeated message id), so a
 * repeated base gets a deterministic `#n` suffix in first-occurrence order — the same rule the
 * step list uses for its own rows.
 */
internal fun conversationRowKeys(rows: List<ConversationRow>): List<String> {
    val seen = HashMap<String, Int>()
    return rows.map { row ->
        val base = when (row) {
            is ConversationRow.Message -> "conv-message:${row.item.id.ifBlank { "message" }}"
            is ConversationRow.Thinking ->
                "conv-thinking:${row.items.firstOrNull()?.id.orEmpty().ifBlank { "thinking" }}"
            is ConversationRow.Workflow ->
                "conv-workflow:${row.item.toolCallId?.takeIf { it.isNotBlank() } ?: row.item.id.ifBlank { "workflow" }}"
            is ConversationRow.BackgroundTask ->
                "conv-background:${row.item.toolCallId?.takeIf { it.isNotBlank() } ?: row.item.id.ifBlank { "background" }}"
            is ConversationRow.Agent ->
                "conv-agent:${row.item.toolCallId?.takeIf { it.isNotBlank() } ?: row.item.id.ifBlank { "agent" }}"
            is ConversationRow.Tools ->
                "conv-tools:${row.items.firstOrNull()?.let(::stepKeyOf) ?: "tool"}"
        }
        val count = seen[base] ?: 0
        seen[base] = count + 1
        if (count == 0) base else "$base#$count"
    }
}

/** Work rows sit close together; a message boundary keeps the wider reading gap. */
internal fun conversationRowGap(previous: ConversationRow?, current: ConversationRow): Dp {
    if (previous == null) return 0.dp
    val previousWork = previous is ConversationRow.Tools || previous is ConversationRow.Thinking
    val currentWork = current is ConversationRow.Tools || current is ConversationRow.Thinking
    return if (previousWork && currentWork) Spacing.xs else Spacing.md
}

/** One quiet summary line per tool run: real counts, real first step, one door. */
internal fun conversationSummaryDescription(row: ConversationRow.Tools): String = buildList {
    if (row.thinkingCount > 0) add("思考 ${row.thinkingCount} 次")
    add("查看执行步骤：${row.items.size} 步")
    if (row.digest.isNotBlank()) add(row.digest)
    if (row.failed > 0) add("${row.failed} 失败")
    if (row.running > 0) add("${row.running} 进行中")
    if (row.unknown > 0) add("${row.unknown} 状态未确认")
}.joinToString("，")

/**
 * A conservative, human-readable summary made only from the tool's actual name and arguments.
 *
 * The row is one line on a phone, so it says what the call *did* ("读取 /repo/a.kt") instead of
 * repeating the tool's own name and a JSON fragment. A `description` argument, when the tool
 * sends one, is the tool's own words and wins; otherwise a handful of name/argument pairs are
 * mapped, and anything unrecognized falls back to `name · argument preview`.
 */
internal fun toolOperationSummary(item: LiveTimelineItem): String {
    val parsed = item.toolArgs?.trim()?.takeIf { it.startsWith("{") }?.let {
        runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull()
    }
    fun value(key: String): String? =
        (parsed?.get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
    value("description")?.let { return it }

    val name = item.toolName.orEmpty().lowercase()
    val path = value("path") ?: value("file_path") ?: value("filePath")
    val summary = when {
        name.contains("read") && path != null -> "读取 $path"
        (name.contains("edit") || name.contains("patch")) && path != null -> "修改 $path"
        name.contains("write") && path != null -> "写入 $path"
        name.contains("bash") || name == "shell" ->
            value("command")?.let { "执行 ${it.replace(Regex("\\s+"), " ").trim()}" }
        name.contains("search") || name.contains("grep") || name.contains("find") ->
            value("pattern")?.let { "搜索 $it" }
        else -> null
    }
    return summary ?: buildList {
        item.toolName?.takeIf(String::isNotBlank)?.let(::add)
        toolArgumentPreview(item).takeIf(String::isNotBlank)?.let(::add)
    }.joinToString(" · ").ifBlank { item.toolName?.takeIf(String::isNotBlank) ?: "工具操作" }
}

@Composable
internal fun ConversationTimeline(
    rows: List<ConversationRow>,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(),
    onOpenPath: (String) -> Unit = {},
    onOpenUrl: (String) -> Unit = {},
    onFork: ((String) -> Unit)? = null,
    enabled: Boolean = true,
    onQuote: ((LiveTimelineItem) -> Unit)? = null,
    onAnnotate: ((LiveTimelineItem) -> Unit)? = null,
    onLoadImages: (() -> Unit)? = null,
    /** Compact sync: the step sheet says what is missing and offers the one existing loader. */
    fullDetailLoading: Boolean = false,
    fullDetailError: String? = null,
    onLoadFullDetail: () -> Unit = {},
    /**
     * Real Workbench work of the open session, already reduced by the screen to what may be
     * shown (a snapshot that is not live is passed as stale). Null draws no line at all.
     */
    work: LiveSubagentWorkflow? = null,
    workStale: Boolean = false,
    /** Raw background snapshot; only tasks without a timeline row are projected into the tail. */
    background: LiveBackgroundSnapshot? = null,
    backgroundStale: Boolean = false,
    onOpenBackgroundTask: (String) -> Unit = {},
    /** Original work snapshot; the existing read-only subagent sheet opens for one exact agent. */
    onOpenAgent: (String) -> Unit = {},
    /**
     * The real end of the conversation — the agent's own status line, the background card and
     * the proof-job entry — appended as one list item after the transcript (see
     * docs/conversation-unified-view-plan.md).
     */
    tail: ConversationTail = ConversationTail(),
    onOpenBackground: () -> Unit = {},
    onOpenProofJobs: () -> Unit = {},
    /**
     * Older-history row in front of the transcript: "load earlier", its spinner or its failure,
     * and the offline/capped/dropped statements. Null or invisible draws no item at all.
     */
    history: ConversationHistoryHeader? = null,
    onLoadOlder: () -> Unit = {},
) {
    // Which tool run has its step list open, by that run's stable identity — never by position
    // and never keyed on the snapshot itself. `remember(rows)` used to compare whole rows, so any
    // streaming output or arriving full record closed the sheet the reader had just opened;
    // anchoring on the run keeps it open (with the new content) and only a run that really
    // disappears closes it.
    var openGroupKey by remember { mutableStateOf<String?>(null) }
    // Keys are pure content-stable identities; remembering them is only a cache, not state.
    val rowKeys = remember(rows) { conversationRowKeys(rows) }
    // The opened run is resolved from its key on every snapshot, so the sheet follows the same
    // run as its content grows (streaming output, late full record, one more step) and shows the
    // new content; a repeated identity keeps its deterministic `#n` ordinal, so a duplicate run
    // that vanishes closes the sheet instead of silently opening its neighbour.
    val openTarget = openGroupKey?.let { key ->
        val index = rowKeys.indexOf(key)
        (rows.getOrNull(index) as? ConversationRow.Tools)?.let { group -> index to group }
    }
    // Only a run that is really gone (compacted away, truncated, turn deleted) closes the sheet;
    // the stale key is cleared so the same identity arriving later does not reopen it by surprise.
    LaunchedEffect(openGroupKey, openTarget == null) {
        if (openGroupKey != null && openTarget == null) openGroupKey = null
    }

    // The detail sheet follows the same stable launch identity across streaming snapshots.
    var openWorkflowKey by remember { mutableStateOf<String?>(null) }
    val openWorkflowTarget = openWorkflowKey?.let { key ->
        val index = rowKeys.indexOf(key)
        (rows.getOrNull(index) as? ConversationRow.Workflow)
    }
    LaunchedEffect(openWorkflowKey, openWorkflowTarget == null) {
        if (openWorkflowKey != null && openWorkflowTarget == null) openWorkflowKey = null
    }

    // Exact association is resolved first; only unrepresented work remains at the bottom.
    // The timeline rows, status bar and session menu intentionally keep the original snapshot.
    val summaryWork = remember(work, rows) { workOutsideTimelineRows(work, rows) }
    val visibleBackground = remember(background, rows) { backgroundOutsideTimeline(background, rows) }
    // Callers that already provide a tail summary keep that API; the screen supplies the raw
    // snapshot, which is the only form that can remove exactly represented tasks.
    val visibleBackgroundSummary = remember(background, visibleBackground, tail) {
        if (background != null) backgroundSummary(visibleBackground) else tail.background
    }
    // Only content-stable identities take part, so a cache refresh that adds no row keeps the
    // list (and its scroll anchor) untouched.
    val workSummary = remember(summaryWork) { liveWorkSummary(summaryWork) }
    val showWorkSummary = summaryWork != null && workSummary.hasAny
    // The open sheet is anchored on the snapshot it was opened for, never on the row: streaming
    // work keeps it open and updates it, and it only closes when nothing is left to show.
    var workSummaryOpen by remember { mutableStateOf(false) }
    LaunchedEffect(workSummaryOpen, showWorkSummary) {
        if (workSummaryOpen && !showWorkSummary) workSummaryOpen = false
    }

    // Where the reader was before older history was asked for. Recorded on the tap (while the
    // header is still the first visible item) and applied once the rows really were prepended,
    // so the row being read stays under the thumb instead of the list jumping to the new rows
    // or to the newest message.
    var pendingAnchor by remember { mutableStateOf<ConversationScrollAnchor?>(null) }
    val showHistory = history?.visible == true
    val visibleTail = tail.copy(
        background = visibleBackgroundSummary,
        backgroundStale = visibleBackgroundSummary != null &&
            (if (background != null) backgroundStale else tail.backgroundStale),
    )
    val showTail = (summaryWork != null && showWorkSummary) || !visibleTail.isEmpty
    // Non-null exactly when the top item is laid out, so the builder below reads one value.
    val historyHeader = history?.takeIf { it.visible }
    LaunchedEffect(rowKeys, showHistory, showTail) {
        val anchor = pendingAnchor ?: return@LaunchedEffect
        pendingAnchor = null
        val keys = conversationItemKeys(rowKeys, showHistory, showTail)
        val index = restoredConversationIndex(anchor, keys) ?: return@LaunchedEffect
        state.scrollToItem(index, -anchor.offset)
    }

    LazyColumn(
        state = state,
        modifier = modifier.fillMaxWidth().testTag(ConversationListTag),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        if (historyHeader != null) {
            item(key = ConversationHistoryKey) {
                ConversationHistoryHeaderRow(
                    header = historyHeader,
                    onLoadOlder = {
                        pendingAnchor = captureConversationAnchor(state)
                        onLoadOlder()
                    },
                )
            }
        }
        itemsIndexed(rows, key = { index, _ -> rowKeys[index] }) { index, row ->
            Column(
                Modifier.fillMaxWidth().padding(
                    top = if (index == 0 && historyHeader != null) Spacing.md
                    else conversationRowGap(rows.getOrNull(index - 1), row),
                ),
            ) {
                when (row) {
                    is ConversationRow.Message -> NativeMessageCard(
                        item = row.item,
                        onOpenPath = onOpenPath,
                        onOpenUrl = onOpenUrl,
                        onFork = onFork,
                        enabled = enabled,
                        onQuote = onQuote,
                        onAnnotate = onAnnotate,
                        compactUser = true,
                        compactAssistant = !row.isUser,
                        onLoadImages = onLoadImages,
                    )
                    is ConversationRow.Thinking -> ConversationThinkingRow(row.count)
                    is ConversationRow.Workflow -> ConversationWorkflowRow(
                        row = row,
                        stale = workStale,
                        onOpen = { openWorkflowKey = rowKeys[index] },
                    )
                    is ConversationRow.BackgroundTask -> ConversationBackgroundTaskRow(
                        row = row,
                        stale = backgroundStale,
                        onOpen = { onOpenBackgroundTask(row.task.taskId) },
                    )
                    is ConversationRow.Agent -> ConversationAgentRow(
                        row = row,
                        stale = workStale,
                        onOpen = { onOpenAgent(row.agent.id) },
                    )
                    is ConversationRow.Tools -> ConversationToolSummary(
                        row = row,
                        onOpen = {
                            openGroupKey = rowKeys[index]
                            // Compact sync omits arguments/outputs; opening the sheet is the moment
                            // the reader needs them, so reuse the screen's one loader.
                            if (row.items.any { it.toolArgsOmitted || it.toolOutputOmitted || it.imagesOmitted }) {
                                onLoadFullDetail()
                            }
                        },
                    )
                }
            }
        }
        // The tail of the conversation, in reading order: what the main agent is doing now, the
        // real subagent work it delegated, then background commands and proof jobs.
        // One item, so the screen's count is `rows.size + (0 or 1)` — see
        // [conversationItemCount].
        if (showTail) {
            item(key = ConversationTailKey) {
                Column(
                    Modifier.fillMaxWidth().padding(
                        top = if (rows.isNotEmpty() || historyHeader != null) Spacing.md else 0.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    visibleTail.statusLine?.let { ConversationStatusLine(it) }
                    if (summaryWork != null && showWorkSummary) WorkSummaryRow(
                        summary = workSummary,
                        stale = workStale,
                        onOpen = { workSummaryOpen = true },
                    )
                    visibleTail.background?.let { background ->
                        ConversationBackgroundCard(
                            summary = background,
                            stale = visibleTail.backgroundStale,
                            onOpen = onOpenBackground,
                        )
                    }
                    visibleTail.proofJobs?.let { text ->
                        ConversationWorkRow(
                            text = text,
                            actionLabel = "查看证明任务",
                            tag = ConversationProofJobsTag,
                            onOpen = onOpenProofJobs,
                        )
                    }
                }
            }
        }
    }

    openTarget?.let { (_, group) ->
        StepListSheet(
            steps = group.items,
            onDismiss = { openGroupKey = null },
            loading = fullDetailLoading,
            error = fullDetailError,
            onLoadFullDetail = onLoadFullDetail,
            // Passed through, not wrapped: the same openers the message cards already use, so a
            // step that names `docs/report.html` or an absolute path opens the existing preview.
            onOpenPath = onOpenPath,
            onOpenUrl = onOpenUrl,
        )
    }

    openWorkflowTarget?.let { row ->
        WorkflowDetailSheet(
            workflow = row.workflow,
            launch = row.launch,
            stale = workStale,
            onDismiss = { openWorkflowKey = null },
        )
    }

    if (workSummaryOpen && summaryWork != null) {
        WorkSummarySheet(
            work = summaryWork,
            stale = workStale,
            onDismiss = { workSummaryOpen = false },
        )
    }
}

/** Key of the single appended end-of-conversation item (status line, work, background). */
internal const val ConversationTailKey = "conv-tail"

/**
 * Exact number of `LazyColumn` items [ConversationTimeline] will lay out for one snapshot.
 *
 * The subagent summary lives inside the appended tail item, so it never adds an item of its
 * own: that is what keeps the empty-state guard and the scroll follower in step with the list.
 * This applies the same bottom-work and background projections as the timeline. Represented
 * work alone therefore adds no tail item; an unrepresented agent still counts one.
 */
internal fun conversationItemCount(
    rows: List<ConversationRow>,
    work: LiveSubagentWorkflow?,
    tail: ConversationTail,
    /** The top history item counts too: it is one `LazyColumn` item in front of the rows. */
    history: ConversationHistoryHeader? = null,
    /** Raw snapshot, before removing exactly represented tasks; same projection as the list. */
    background: LiveBackgroundSnapshot? = null,
): Int {
    val summaryWork = workOutsideTimelineRows(work, rows)
    val workShown = summaryWork != null && liveWorkSummary(summaryWork).hasAny
    val visibleTail = tail.copy(
        background = if (background != null) {
            backgroundSummary(backgroundOutsideTimeline(background, rows))
        } else tail.background,
    )
    val tailItems = if (workShown || !visibleTail.isEmpty) 1 else 0
    val historyItems = if (history?.visible == true) 1 else 0
    return historyItems + rows.size + tailItems
}

/** Written status for a live snapshot, or an explicitly historical status for cached data. */
internal fun workflowTimelineStatus(workflow: LiveWorkflowRecord, stale: Boolean): String =
    if (stale) "上次同步：${liveWorkStatusLabel(workflow.status)}（状态可能已变化）"
    else liveWorkStatusLabel(workflow.status)

/** One launch in its original transcript position; the only action is opening read-only detail. */
@Composable
private fun ConversationWorkflowRow(
    row: ConversationRow.Workflow,
    stale: Boolean,
    onOpen: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val workflow = row.workflow
    val status = workflowTimelineStatus(workflow, stale)
    val description = listOfNotNull(
        "查看工作流详情：${workflow.label}",
        "调用 ${row.launch.toolCallId}",
        status,
        workflow.progressLabel,
        if (stale) "只读" else null,
    ).joinToString("，")
    Row(
        Modifier.fillMaxWidth()
            .testTag(WorkflowRowTag)
            .clip(Radii.chip)
            .clickable(onClickLabel = "查看工作流 ${workflow.label}", role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        when {
            workflow.hasFailed -> FailureGlyph()
            workflow.isActive && !stale -> PulsingDot(
                scheme.primary,
                modifier = Modifier.testTag(WorkflowRowRunningTag),
            )
            workflow.isActive || workflow.isPaused -> StatusDot(scheme.onSurfaceVariant, size = 6.dp)
            else -> SuccessGlyph(tint = scheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(
                workflow.label,
                style = PiType.footnote.copy(fontWeight = FontWeight.SemiBold),
                color = if (workflow.hasFailed) scheme.error else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull("工作流", status, workflow.progressLabel).joinToString(" · "),
                style = PiType.caption,
                color = if (workflow.hasFailed) scheme.error else scheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (stale) Text(
                "上次同步 · 只读",
                style = PiType.micro,
                color = scheme.onSurfaceVariant,
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = scheme.onSurfaceVariant,
        )
    }
}

internal const val WorkflowRowTag = "conversation-workflow-row"
internal const val WorkflowRowRunningTag = "conversation-workflow-running"
internal const val BackgroundTaskRowTag = "conversation-background-row"
internal const val BackgroundTaskRunningTag = "conversation-background-running"
internal const val AgentRowTag = "conversation-agent-row"
internal const val AgentRunningTag = "conversation-agent-running"

/** One exact background launch, with its current snapshot state at its original call position. */
@Composable
private fun ConversationBackgroundTaskRow(
    row: ConversationRow.BackgroundTask,
    stale: Boolean,
    onOpen: () -> Unit,
) {
    val task = row.task
    val title = task.title.trim().ifEmpty {
        task.command.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    }.ifEmpty { task.taskId }
    val status = liveWorkStatusLabel(task.status)
    val detail = listOfNotNull("后台", status, task.exitCode?.let { "exit $it" }).joinToString(" · ")
    ConversationWorkLine(
        title = title,
        detail = detail,
        stale = stale,
        failed = backgroundTaskPhase(task.status).let {
            it == BackgroundTaskPhase.FAILED || it == BackgroundTaskPhase.TIMED_OUT
        },
        active = task.status == "running" || task.status == "starting",
        actionLabel = "查看后台命令：$title",
        description = listOfNotNull("查看后台命令：$title", detail, if (stale) "只读" else null)
            .joinToString("，"),
        tag = BackgroundTaskRowTag,
        runningTag = BackgroundTaskRunningTag,
        onOpen = onOpen,
    )
}

/** One exact subagent launch; a tap opens the existing read-only work detail. */
@Composable
private fun ConversationAgentRow(
    row: ConversationRow.Agent,
    stale: Boolean,
    onOpen: () -> Unit,
) {
    val agent = row.agent
    val detail = "子 Agent · ${liveWorkStatusLabel(agent.status)}"
    ConversationWorkLine(
        title = agent.label,
        detail = detail,
        stale = stale,
        failed = agent.hasAttention && !agent.isActive,
        active = agent.isActive,
        actionLabel = "查看子 Agent：${agent.label}",
        description = listOfNotNull("查看子 Agent：${agent.label}", detail, if (stale) "只读" else null)
            .joinToString("，"),
        tag = AgentRowTag,
        runningTag = AgentRunningTag,
        onOpen = onOpen,
    )
}

/** The quiet, minimum-48dp row shared by background and subagent launches. */
@Composable
private fun ConversationWorkLine(
    title: String,
    detail: String,
    stale: Boolean,
    failed: Boolean,
    active: Boolean,
    actionLabel: String,
    description: String,
    tag: String,
    runningTag: String,
    onOpen: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .testTag(tag)
            .clip(Radii.chip)
            .clickable(onClickLabel = actionLabel, role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        when {
            failed -> FailureGlyph()
            active && !stale -> PulsingDot(scheme.primary, modifier = Modifier.testTag(runningTag))
            active -> StatusDot(scheme.onSurfaceVariant, size = 6.dp)
            else -> SuccessGlyph(tint = scheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(
                title,
                style = PiType.footnote.copy(fontWeight = FontWeight.SemiBold),
                color = if (failed) scheme.error else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                detail,
                style = PiType.caption,
                color = if (failed) scheme.error else scheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (stale) Text("上次同步 · 只读", style = PiType.micro, color = scheme.onSurfaceVariant)
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = scheme.onSurfaceVariant,
        )
    }
}

/**
 * A block of consecutive tool calls as one quiet line — the shape Claude Code's phone app uses
 * for "what ran", not a shrunken card. It is a door, never a fold: the steps themselves are
 * too long to inline, so a tap opens [StepListSheet].
 *
 * One line, always: the step count, the operation summary, and a status word only when it is
 * not "done" (the check glyph already says that). The summary keeps the reader's information
 * density instead of wrapping a count block into three rows on a narrow phone.
 */
@Composable
private fun ConversationToolSummary(row: ConversationRow.Tools, onOpen: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val description = remember(row) { conversationSummaryDescription(row) }
    Row(
        Modifier.fillMaxWidth()
            .testTag(ConversationToolSummaryTag)
            .clip(Radii.chip)
            .clickable(
                onClickLabel = "查看 ${row.items.size} 个执行步骤",
                role = Role.Button,
                onClick = onOpen,
            )
            .semantics(mergeDescendants = true) { contentDescription = description }
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        when {
            // A failure is a red cross, and the same line says `N 失败` in words: shape and
            // text both carry the state, so colour is never the only signal.
            row.failed > 0 -> FailureGlyph()
            row.running > 0 -> PulsingDot(scheme.primary)
            row.allDone -> SuccessGlyph()
            else -> StatusDot(scheme.onSurfaceVariant, size = 6.dp)
        }
        if (row.thinkingCount > 0) {
            ThinkingSpark(scheme.onSurfaceVariant)
            Text(
                thinkingLabel(row.thinkingCount),
                style = PiType.caption,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Text(
            "${row.items.size} 步",
            style = PiType.caption.copy(fontWeight = FontWeight.Medium),
            color = scheme.onSurfaceVariant,
            maxLines = 1,
        )
        toolKind(row.focus.toolName)?.let { kind ->
            ToolKindIcon(kind = kind, size = 14.dp)
        }
        Text(
            row.digest,
            style = PiType.monoMicro,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        val status = when {
            row.failed > 0 -> "${row.failed} 失败"
            row.running > 0 -> "${row.running} 运行中"
            else -> null
        }
        if (status != null) Text(
            status,
            style = PiType.micro,
            color = if (row.failed > 0) scheme.error else scheme.primary,
            maxLines = 1,
        )
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = scheme.onSurfaceVariant,
        )
    }
}

/** A small four-point spark, drawn here because the core icon set has no light bulb. */
@Composable
private fun ThinkingSpark(tint: Color) {
    Canvas(Modifier.size(14.dp)) {
        val strokeWidth = 1.dp.toPx()
        val center = size.minDimension / 2f
        val inner = size.minDimension * 0.18f
        val outer = size.minDimension * 0.44f
        listOf(
            Offset(center, center - inner) to Offset(center, center - outer),
            Offset(center, center + inner) to Offset(center, center + outer),
            Offset(center - inner, center) to Offset(center - outer, center),
            Offset(center + inner, center) to Offset(center + outer, center),
        ).forEach { (start, end) -> drawLine(tint, start, end, strokeWidth) }
    }
}

/** A single quiet thinking line, with the same accessible count as the old badge. */
@Composable
private fun ConversationThinkingRow(count: Int) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = "思考 $count 次" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        ThinkingSpark(MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            thinkingLabel(count),
            style = PiType.caption,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}