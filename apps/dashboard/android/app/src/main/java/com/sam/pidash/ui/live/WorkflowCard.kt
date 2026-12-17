package com.sam.pidash.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.sam.pidash.data.remote.LiveWorkflowRecord
import com.sam.pidash.data.remote.LiveWorkflowStage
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

internal const val WorkflowRowTag = "conversation-workflow-row"
internal const val WorkflowRowRunningTag = "conversation-workflow-running"
internal const val WorkflowStageProgressTag = "conversation-workflow-stage-progress"

private val WorkflowSettledStatuses = setOf(
    "completed", "succeeded", "success", "done", "finished", "skipped", "exited",
    "failed", "failure", "error", "cancelled", "canceled", "interrupted",
)
private val SuccessfulTerminalStatuses = setOf("completed", "succeeded", "success", "done", "finished", "skipped", "exited")
private val StageCompletedStatuses = setOf("completed", "succeeded", "success", "done", "finished", "skipped")
private val StageFailedStatuses = setOf("failed", "failure", "error")
private val StageActiveStatuses = setOf("running", "queued", "in_progress", "active", "starting", "busy")

/** One workflow launch stays at its call position through running, failure and completion. */
@Composable
internal fun ConversationWorkflowRow(
    row: ConversationRow.Workflow,
    stale: Boolean,
    onOpen: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val workflow = row.workflow
    val status = workflowTimelineStatus(workflow, stale)
    val failed = workflow.hasFailed || row.completion?.let(::workCompletionFailed) == true
    val terminal = workflow.status.trim().lowercase() in WorkflowSettledStatuses
    val completed = !failed && terminal
    val headerStatus = if (terminal) liveWorkStatusLabel(workflow.status) else status
    val output = workCompletionExcerpt(row.completion)
    val description = listOfNotNull(
        "查看工作流详情：${workflow.label}",
        "调用 ${row.launch.toolCallId}",
        status,
        workflow.progressLabel,
        output,
        if (stale) "只读" else null,
    ).joinToString("，")

    Column(
        Modifier.fillMaxWidth()
            .testTag(WorkflowRowTag)
            .clip(Radii.card)
            .background(
                if (failed) scheme.errorContainer.copy(alpha = Tints.Tint)
                else scheme.surface,
            )
            .border(Hairline, scheme.outline.copy(alpha = Tints.Hairline), Radii.card)
            .clickable(onClickLabel = "查看工作流 ${workflow.label}", role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            when {
                failed -> FailureGlyph()
                completed && workflow.status.trim().lowercase() in SuccessfulTerminalStatuses -> SuccessGlyph(tint = scheme.onSurfaceVariant)
                completed -> StatusDot(scheme.onSurfaceVariant, size = 6.dp)
                workflow.isActive && !stale -> PulsingDot(
                    scheme.primary,
                    modifier = Modifier.testTag(WorkflowRowRunningTag),
                )
                workflow.isActive || workflow.isPaused -> StatusDot(scheme.onSurfaceVariant, size = 6.dp)
                else -> SuccessGlyph(tint = scheme.onSurfaceVariant)
            }
            Text(
                workflow.label,
                modifier = Modifier.weight(1f),
                style = PiType.footnote.copy(fontWeight = FontWeight.SemiBold),
                color = if (failed) scheme.error else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                headerStatus,
                style = PiType.caption,
                color = if (failed) scheme.error else scheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = scheme.onSurfaceVariant,
            )
        }
        if (!terminal || failed) {
            if (workflow.stageCount > 0) WorkflowStageProgress(workflow)
            if (workflow.stages.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    workflow.stages.take(4).forEachIndexed { index, stage ->
                        WorkflowStageLine(
                            stage,
                            current = workflow.currentStage == index,
                            animate = !stale && !failed,
                        )
                    }
                    val remaining = workflow.stages.size - 4
                    if (remaining > 0) Text(
                        "还有 $remaining 个阶段",
                        style = PiType.caption,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            } else workflow.progressLabel?.let { progress ->
                Text(
                    progress,
                    style = PiType.caption,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            workflowFailureExplanation(row)?.let { failure ->
                Text(
                    failure,
                    style = PiType.caption,
                    color = scheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        output?.let {
            Text(
                it,
                style = PiType.footnote,
                color = scheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (terminal && !failed) workflow.progressLabel?.let { progress ->
            Text(
                progress,
                style = PiType.micro,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (stale) Text(
            "上次同步 · 只读",
            style = PiType.micro,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** A failed task's own error is preferred; otherwise its real name identifies the failure. */
private fun workflowFailureExplanation(row: ConversationRow.Workflow): String? {
    if (!row.workflow.hasFailed && row.completion?.let(::workCompletionFailed) != true) return null
    val task = row.workflow.stages.flatMap { it.tasks }.firstOrNull { it.status.lowercase() in StageFailedStatuses }
    return task?.error?.takeIf { it.isNotBlank() }?.let { "错误：$it" } ?: task?.label
}

@Composable
private fun WorkflowStageProgress(workflow: LiveWorkflowRecord) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().height(3.dp).testTag(WorkflowStageProgressTag),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        repeat(workflow.stageCount) { index ->
            val stage = workflow.stages.getOrNull(index)
            val color = when {
                stage?.status?.lowercase() in StageFailedStatuses -> scheme.error
                stage != null && stage.status.lowercase() in StageCompletedStatuses -> scheme.secondary
                stage == null && index < (workflow.currentStage ?: 0) -> scheme.secondary
                workflow.currentStage == index -> scheme.primary
                else -> scheme.surfaceVariant
            }
            Box(Modifier.weight(1f).height(3.dp).background(color, Radii.chip))
        }
    }
}

@Composable
private fun WorkflowStageLine(stage: LiveWorkflowStage, current: Boolean, animate: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val failed = stage.status.lowercase() in StageFailedStatuses
    val completed = stage.status.lowercase() in StageCompletedStatuses
    val active = stage.status.lowercase() in StageActiveStatuses
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        when {
            failed -> FailureGlyph()
            completed -> SuccessGlyph(tint = scheme.secondary)
            (current || active) && animate -> PulsingDot(scheme.primary)
            current || active -> StatusDot(scheme.onSurfaceVariant, size = 6.dp)
            else -> StatusDot(scheme.onSurfaceVariant, size = 6.dp)
        }
        Text(
            stage.label,
            modifier = Modifier.weight(1f),
            style = PiType.caption.copy(fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal),
            color = when {
                failed -> scheme.error
                current -> scheme.onSurface
                else -> scheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "${stage.tasks.size} 项",
            style = PiType.micro,
            color = if (failed) scheme.error else scheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}
