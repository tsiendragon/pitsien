package com.sam.pidash.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sam.pidash.data.remote.LiveSubagentRecord
import com.sam.pidash.data.remote.LiveSubagentWorkflow
import com.sam.pidash.data.remote.LiveWorkCompletion
import com.sam.pidash.data.remote.LiveWorkflowRecord
import com.sam.pidash.data.remote.liveWorkStatusLabel
import com.sam.pidash.ui.common.FailureGlyph
import com.sam.pidash.ui.common.PulsingDot
import com.sam.pidash.ui.common.StatusDot
import com.sam.pidash.ui.common.SuccessGlyph
import com.sam.pidash.ui.theme.Hairline
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.ui.theme.Tints

/** Tag on the sheet's scrolling body, so tests can scroll it and read what it lists. */
internal const val WorkSummarySheetTag = "work-summary-sheet"

/** The one title used by the conversation line, the sheet and the session menu. */
internal const val WorkSummaryTitle = "子 Agent / 工作流"

/**
 * Title of the sheet's completion section. It holds every settled record the snapshot carries —
 * failed jobs included — so it says "结果记录", not "已完成的工作".
 */
internal const val WorkResultSectionTitle = "结果记录"

/** Tags on a completion row's state glyph, so a test can prove a failure never shows a check. */
internal const val CompletionGlyphFailedTag = "completion-glyph-failed"
internal const val CompletionGlyphDoneTag = "completion-glyph-done"

/** Statuses whose completion row must read as a failure, never as a check mark. */
private val FAILED_STATUSES = setOf("failed", "failure", "error")

/** Said instead of a result whenever a completion record carries no body. */
internal const val WorkOutputMissing = "接口未提供输出正文"

/** Settled states a record may report once its work is over. */
private val WORK_SETTLED_STATUSES = setOf(
    "completed", "succeeded", "success", "done", "finished", "skipped", "cancelled", "canceled",
)

/**
 * One real work item as the summary line may say it: the Workbench's own `label`, plus the
 * workflow's own stage/task progress when it published one. [failed] is the record's own
 * status, so the line can show the shared failure cross instead of a neutral dot.
 */
internal data class LiveWorkItem(
    val label: String,
    val progress: String? = null,
    val failed: Boolean = false,
)

/** Longest result excerpt the one-line summary may show; the sheet has the whole body. */
private const val WORK_RESULT_EXCERPT = 48

/**
 * Real counts for one Workbench snapshot, derived once so the conversation line and the sheet
 * can never disagree.
 *
 * - running: agents and workflows the Workbench reports as active;
 * - pending: the ones that need a human (attention/stalled agents, failed or paused workflows)
 *   — the Workbench owns retry and approval, so this client only counts them;
 * - completed: records that already settled, where a `subagent-workbench-completion` record
 *   covers a job the current snapshot no longer lists.
 *
 * The labels behind the counts are kept too: a reader needs to know *which* job is running, not
 * only how many. Nothing here is estimated — every value comes from a field the projection
 * actually read, and a workflow's progress is its own `currentStage`/task counts.
 */
internal data class LiveWorkSummary(
    val agentsRunning: Int = 0,
    val agentsPending: Int = 0,
    val workflowsActive: Int = 0,
    val workflowsPending: Int = 0,
    val completed: Int = 0,
    /** Running work in the order the Workbench published it, labels and real progress only. */
    val runningItems: List<LiveWorkItem> = emptyList(),
    /** Work that needs a human, never overlapping [runningItems]. */
    val pendingItems: List<LiveWorkItem> = emptyList(),
    /** First line of the newest completion that really carried a result body. */
    val latestResult: String? = null,
) {
    val running: Int get() = agentsRunning + workflowsActive
    val pending: Int get() = agentsPending + workflowsPending
    val active: Int get() = running + pending
    val hasAny: Boolean get() = active > 0 || completed > 0

    /** Written out in words, so the line survives greyscale, a screenshot and TalkBack. */
    val parts: List<String>
        get() = buildList {
            if (running > 0) add("$running 项进行中")
            if (pending > 0) add("$pending 项待处理")
            if (completed > 0) add("$completed 项已完成")
        }

    val headline: String? get() = parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")

    /** The one item a reader needs first: running work, else the work waiting for them. */
    val focus: LiveWorkItem? get() = runningItems.firstOrNull() ?: pendingItems.firstOrNull()

    /**
     * Whether the focused record really reported a failure. Only then may the summary line show
     * the red cross: work that merely waits for a human (`待处理`) keeps the quiet dot, because a
     * cross there would claim something broke when nothing did.
     */
    val focusFailed: Boolean get() = focus?.failed == true

    /**
     * The single line the conversation draws.
     *
     * Priority is what is happening *now*: the real label of the running work (one item names
     * itself, several become `名称 等 N 项`), the state word, and a workflow's own progress. With
     * nothing active, a settled snapshot collapses to how many results were recorded, so the
     * door stays one line instead of listing history nobody asked for.
     */
    val primaryLine: String?
        get() {
            val first = focus
            return when {
                first != null -> listOfNotNull(
                    if (active > 1) "${first.label} 等 $active 项" else first.label,
                    if (runningItems.isNotEmpty()) "运行中" else "待处理",
                    first.progress,
                ).joinToString(" · ")
                completed > 0 -> "$completed 项结果记录"
                else -> null
            }
        }
}

internal fun liveWorkSummary(work: LiveSubagentWorkflow?): LiveWorkSummary {
    if (work == null) return LiveWorkSummary()
    val listed = buildSet {
        work.agents.forEach { add(it.id) }
        work.workflows.forEach { add(it.id) }
    }
    // A completion whose job is still listed would otherwise count twice.
    val unlistedCompletions = work.completions.count { it.workId !in listed }
    return LiveWorkSummary(
        agentsRunning = work.agentsRunning,
        agentsPending = work.agentsAttention,
        workflowsActive = work.workflowsActive,
        workflowsPending = work.workflowsFailed + work.workflowsPaused,
        completed = work.agents.count { it.status in WORK_SETTLED_STATUSES } +
            work.workflows.count { it.status in WORK_SETTLED_STATUSES } +
            unlistedCompletions,
        // A record that is active is listed as running even when it also needs attention;
        // everything else that needs a human is pending. Neither list can hold a record twice.
        runningItems = work.agents.filter { it.isActive }.map { LiveWorkItem(it.label) } +
            work.workflows.filter { it.isActive }
                .map { LiveWorkItem(it.label, it.progressLabel, it.hasFailed) },
        pendingItems = work.agents.filter { it.hasAttention && !it.isActive }.map { LiveWorkItem(it.label) } +
            work.workflows.filter { (it.hasFailed || it.isPaused) && !it.isActive }
                .map { LiveWorkItem(it.label, it.progressLabel, it.hasFailed) },
        latestResult = work.completions.lastOrNull { !it.output.isNullOrBlank() }?.output
            ?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.let { line ->
                if (line.length > WORK_RESULT_EXCERPT) line.take(WORK_RESULT_EXCERPT - 1) + "…" else line
            },
    )
}

/**
 * The conversation's lightweight summary line: same grey block shape as the tool-run summary,
 * one door.
 *
 * It exists only while the snapshot has something to say (see [liveWorkSummary]); a session
 * with no subagent/workflow record renders no row at all, so no empty chrome is added.
 *
 * The breathing dot is the only motion, and it never carries the state by itself: the line
 * beside it names the real job and says `运行中` / `待处理` in words, so a screenshot, a greyscale
 * render or TalkBack reads the same thing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorkSummaryRow(
    summary: LiveWorkSummary,
    stale: Boolean,
    onOpen: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val description = remember(summary, stale) {
        buildList {
            add("查看$WorkSummaryTitle")
            summary.primaryLine?.let(::add)
            if (summary.primaryLine == null) addAll(summary.parts)
            if (stale) add("上次同步，只读")
        }.joinToString("，")
    }
    Row(
        Modifier.fillMaxWidth()
            .testTag(WorkSummaryRowTag)
            .clip(Radii.chip)
            .background(scheme.surfaceVariant.copy(alpha = Tints.Block))
            .clickable(onClickLabel = "查看$WorkSummaryTitle", role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        when {
            // Something is happening: breathe, whatever else the snapshot also reports. The tag
            // is the motion's test hook — the state word beside it carries the meaning.
            // A kept (stale) snapshot is real history, so it stays visible, but motion is the one
            // signal that reads as "now": it gets the quiet dot and the line below says
            // 上次同步 · 只读 instead of claiming the work is running.
            summary.running > 0 -> if (stale) {
                StatusDot(scheme.onSurfaceVariant, size = 6.dp)
            } else {
                PulsingDot(
                    scheme.primary,
                    modifier = Modifier.testTag(WorkSummaryRunningTag),
                )
            }
            // A record that really reported a failure gets the shared red cross, exactly like a
            // failed tool run; work that merely waits keeps the quiet dot.
            summary.focusFailed -> FailureGlyph()
            summary.pending > 0 -> StatusDot(scheme.error, size = 6.dp)
            else -> SuccessGlyph()
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(
                WorkSummaryTitle,
                style = PiType.footnote.copy(fontWeight = FontWeight.SemiBold),
                color = scheme.onSurface,
            )
            summary.primaryLine?.let { line ->
                Text(
                    line,
                    style = PiType.caption,
                    color = when {
                        summary.running > 0 -> scheme.onSurfaceVariant
                        summary.pending > 0 -> scheme.error
                        else -> scheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // Only a settled snapshot has room for the result itself, and only when the record
            // really carried a body; the sheet still holds the whole text.
            if (summary.active == 0) summary.latestResult?.let { result ->
                Text(
                    "最近结果：$result",
                    style = PiType.monoMicro,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (stale) Text(
                "上次同步 · 只读",
                style = PiType.micro.copy(fontWeight = FontWeight.SemiBold),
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

/**
 * Read-only subagent/workflow layer, the same `ModalBottomSheet` shape as [StepListSheet].
 *
 * Content is only what the Workbench really publishes: agent `label`/`status`, workflow
 * `currentStage`/`stageCount`/task counts, and the durable `subagent-workbench-completion`
 * metadata plus the summary the Workbench sent (`content`). A completion without a real result
 * body says so ([WorkOutputMissing]) instead of
 * showing a made-up body, and no start/retry/pause/approve control exists — those stay in the
 * Workbench, and a stale snapshot must never become a command surface.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkSummarySheet(
    work: LiveSubagentWorkflow,
    stale: Boolean,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val summary = remember(work) { liveWorkSummary(work) }
    // Every completion is listed, even when the same job is still in the rows above: that row
    // says what is happening, this one says what came back. Only the count in [liveWorkSummary]
    // is de-duplicated.
    val completions = work.completions

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = Radii.sheet,
        containerColor = scheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            Row(
                Modifier.fillMaxWidth().padding(start = Spacing.lg, end = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    Modifier.weight(1f).padding(vertical = Spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
                ) {
                    Text(WorkSummaryTitle, style = PiType.pageTitle)
                    Text(
                        when {
                            stale -> "上次同步 · 只读"
                            summary.headline != null -> summary.headline!!
                            else -> "当前没有子 Agent 或工作流记录"
                        },
                        style = PiType.caption,
                        color = if (!stale && summary.pending > 0) scheme.error else scheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.Filled.Close,
                        "关闭$WorkSummaryTitle",
                        Modifier.size(20.dp),
                        tint = scheme.onSurfaceVariant,
                    )
                }
            }

            if (stale) {
                Column(
                    Modifier.fillMaxWidth()
                        .background(scheme.surfaceVariant.copy(alpha = Tints.Block))
                        .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
                ) {
                    Text(
                        "上次同步 · 只读",
                        style = PiType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = scheme.onSurfaceVariant,
                    )
                    Text(
                        "快照来自上次同步，状态可能已经变化；重新连接后自动更新。",
                        style = PiType.caption,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(color = scheme.outline.copy(alpha = Tints.Hairline))

            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f).testTag(WorkSummarySheetTag),
                contentPadding = PaddingValues(bottom = Spacing.xl),
            ) {
                item(key = "agents-title") {
                    SectionTitle("子 Agent · ${work.agentsTotal}", first = true)
                }
                if (work.agents.isEmpty()) {
                    item(key = "agents-empty") {
                        SectionHint(
                            if (work.agentsTotal > 0) "扩展未提供子 Agent 明细。"
                            else "当前没有普通子 Agent 记录。"
                        )
                    }
                } else {
                    items(work.agents, key = { "agent:${it.id}" }) { agent ->
                        AgentRow(agent)
                    }
                }

                item(key = "workflows-title") {
                    SectionTitle("工作流 · ${work.workflowsTotal}")
                }
                if (work.workflows.isEmpty()) {
                    item(key = "workflows-empty") {
                        SectionHint(
                            if (work.workflowsTotal > 0) "扩展未提供工作流明细。"
                            else "当前没有 Workflow 记录。"
                        )
                    }
                } else {
                    items(work.workflows, key = { "workflow:${it.id}" }) { workflow ->
                        WorkflowRow(workflow)
                    }
                }

                if (completions.isNotEmpty()) {
                    item(key = "completions-title") {
                        SectionTitle("$WorkResultSectionTitle · ${completions.size}")
                    }
                    items(completions, key = { "completion:${it.workId}" }) { completion ->
                        CompletionRow(completion, work)
                    }
                }

                if (!summary.hasAny) {
                    item(key = "empty") {
                        SectionHint("扩展还没有为这个会话发布子 Agent / 工作流状态。")
                    }
                }

                item(key = "read-only") {
                    Text(
                        "只读：启动、重试、暂停和审批仍在 Pi Workbench 中操作。",
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                        style = PiType.caption,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String, first: Boolean = false) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth()
            .padding(
                start = Spacing.lg, end = Spacing.lg,
                top = if (first) Spacing.sm else Spacing.md, bottom = Spacing.xxs,
            ),
        style = PiType.action.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SectionHint(text: String) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.xxs),
        style = PiType.caption,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Status written out next to a glyph, never implied by colour alone. */
@Composable
private fun WorkStatusText(status: String, attention: Boolean, running: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Text(
        liveWorkStatusLabel(status),
        style = PiType.micro.copy(fontWeight = FontWeight.SemiBold),
        color = when {
            attention -> scheme.error
            running -> scheme.primary
            else -> scheme.onSurfaceVariant
        },
        maxLines = 1,
    )
}

/**
 * The row glyph follows the record's own state: something running breathes, a record that really
 * failed gets the shared red cross, work that only waits for a human keeps the quiet dot, and a
 * settled record gets the quiet check. The status word is always written beside it.
 */
@Composable
private fun WorkGlyph(failed: Boolean, attention: Boolean, running: Boolean) {
    val scheme = MaterialTheme.colorScheme
    when {
        running -> PulsingDot(scheme.primary)
        failed -> FailureGlyph()
        attention -> StatusDot(scheme.error, size = 6.dp)
        else -> SuccessGlyph(tint = scheme.onSurfaceVariant)
    }
}

@Composable
private fun AgentRow(agent: LiveSubagentRecord) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        WorkGlyph(failed = false, attention = agent.hasAttention, running = agent.isActive)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(
                agent.label,
                style = PiType.rowTitle,
                color = if (agent.hasAttention) scheme.error else scheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                agent.id,
                style = PiType.monoMicro,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        WorkStatusText(agent.status, attention = agent.hasAttention, running = agent.isActive)
    }
}

@Composable
private fun WorkflowRow(workflow: LiveWorkflowRecord) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        WorkGlyph(
            failed = workflow.hasFailed,
            attention = workflow.hasFailed || workflow.isPaused,
            running = workflow.isActive,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(
                workflow.label,
                style = PiType.rowTitle,
                color = if (workflow.hasFailed) scheme.error else scheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            // Stage and task progress are the Workbench's own numbers, printed verbatim.
            val progress = workflow.progressLabel
            if (progress != null) Text(
                progress,
                style = PiType.caption,
                color = scheme.onSurfaceVariant,
                maxLines = 2,
            )
            Text(
                workflow.id,
                style = PiType.monoMicro,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        WorkStatusText(
            workflow.status,
            attention = workflow.hasFailed || workflow.isPaused,
            running = workflow.isActive,
        )
    }
}

/**
 * One finished job. The completion record carries metadata (`workId/kind/status/sessionId/
 * runId`); a result body is shown only when the record really has one, otherwise the row says
 * so — a reader must never mistake silence for "nothing came back".
 */
@Composable
private fun CompletionRow(completion: LiveWorkCompletion, work: LiveSubagentWorkflow) {
    val scheme = MaterialTheme.colorScheme
    val kind = when (completion.kind) {
        "workflow" -> "工作流"
        null -> null
        else -> "子 Agent"
    }
    val meta = listOfNotNull(
        kind,
        completion.sessionId?.let { "会话 $it" },
        completion.runId?.let { "运行 $it" },
    ).joinToString(" · ")
    // The glyph follows the status the record really reported: a failed job gets the shared red
    // cross (with its "失败" text below), never the tick that means success.
    val failed = completion.status.lowercase() in FAILED_STATUSES
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Box(
            Modifier.size(14.dp)
                .padding(top = Spacing.xxs)
                .testTag(if (failed) CompletionGlyphFailedTag else CompletionGlyphDoneTag),
            contentAlignment = Alignment.Center,
        ) {
            if (failed) FailureGlyph() else SuccessGlyph(tint = scheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(
                work.labelFor(completion.workId) ?: completion.workId,
                style = PiType.rowTitle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                liveWorkStatusLabel(completion.status),
                style = PiType.caption,
                color = if (failed) scheme.error else scheme.onSurfaceVariant,
            )
            if (meta.isNotBlank()) Text(
                meta,
                style = PiType.monoMicro,
                color = scheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val output = completion.output
            if (output.isNullOrBlank()) {
                Text(
                    WorkOutputMissing,
                    style = PiType.caption,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                Text(
                    "结果",
                    style = PiType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = scheme.onSurfaceVariant,
                )
                Text(
                    output,
                    style = PiType.monoMicro,
                    color = scheme.onSurface,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}