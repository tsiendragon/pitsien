package com.sam.pidash.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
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
import com.sam.pidash.domain.model.LiveBackgroundSnapshot
import com.sam.pidash.domain.model.LiveBackgroundTask
import com.sam.pidash.ui.common.PulsingDot
import com.sam.pidash.ui.common.StatusDot
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.ui.theme.Tints

/**
 * The end of the one continuous conversation (docs/conversation-unified-view-plan.md).
 *
 * The main agent's current operation and the real background-command snapshot used to be a
 * permanent band under the title bar plus a view switcher. Both are conversation facts, so they
 * now read as the last lines of the transcript: the agent says what it is doing, the background
 * card says what is still running or how it ended. Nothing here is invented — no duration, no
 * exit code when the protocol has none, and no "unknown" placeholder when there is no record.
 */

/** Background task lifecycle as the extension publishes it (`BackgroundTaskState`). */
internal enum class BackgroundTaskPhase { RUNNING, SUCCEEDED, FAILED, CANCELLED, TIMED_OUT, OTHER }

internal fun backgroundTaskPhase(status: String): BackgroundTaskPhase = when (status) {
    "running", "starting" -> BackgroundTaskPhase.RUNNING
    "succeeded" -> BackgroundTaskPhase.SUCCEEDED
    "failed" -> BackgroundTaskPhase.FAILED
    "cancelled" -> BackgroundTaskPhase.CANCELLED
    "timed_out" -> BackgroundTaskPhase.TIMED_OUT
    // A newer producer may add a state; keep the record instead of hiding it.
    else -> BackgroundTaskPhase.OTHER
}

/** Real counts and the one task a reader needs first (failures, then timeouts, then running). */
internal data class BackgroundSummary(
    val total: Int,
    val running: Int,
    val succeeded: Int,
    val failed: Int,
    val cancelled: Int,
    val timedOut: Int,
    val other: Int,
    val focus: LiveBackgroundTask,
) {
    val isRunning: Boolean get() = running > 0
    val hasFailure: Boolean get() = failed > 0 || timedOut > 0

    /** Counts in words, failures first; never a bare "unknown". */
    val label: String
        get() = buildList {
            if (running > 0) add("$running 个运行中")
            if (failed > 0) add("$failed 个失败")
            if (timedOut > 0) add("$timedOut 个超时")
            if (succeeded > 0) add("$succeeded 个完成")
            if (cancelled > 0) add("$cancelled 个已取消")
            if (other > 0) add("$other 个状态待确认")
            if (isEmpty()) add("$total 个记录")
        }.joinToString(" · ")

    val headline: String get() = "后台 $label"

    /** The focus task's own fields only: title, exit code, error. */
    val detail: String
        get() = listOfNotNull(
            focus.title.takeIf { it.isNotBlank() } ?: focus.taskId,
            focus.exitCode?.let { "exit $it" },
            focus.error?.takeIf { it.isNotBlank() },
        ).joinToString(" · ")

    /** What the tap does, said in words for TalkBack. */
    val actionLabel: String
        get() = if (isRunning) "查看后台命令：$label" else "查看输出尾部：$label"
}

/**
 * The background card's content, or null when the session published no background record at
 * all. An empty snapshot is `null`: the conversation must not claim "后台状态未知".
 */
internal fun backgroundSummary(snapshot: LiveBackgroundSnapshot?): BackgroundSummary? {
    val tasks = snapshot?.tasks.orEmpty()
    if (tasks.isEmpty()) return null
    fun count(phase: BackgroundTaskPhase) = tasks.count { backgroundTaskPhase(it.status) == phase }
    val focus = tasks.firstOrNull { backgroundTaskPhase(it.status) == BackgroundTaskPhase.FAILED }
        ?: tasks.firstOrNull { backgroundTaskPhase(it.status) == BackgroundTaskPhase.TIMED_OUT }
        ?: tasks.firstOrNull { backgroundTaskPhase(it.status) == BackgroundTaskPhase.RUNNING }
        ?: tasks.last()
    return BackgroundSummary(
        total = tasks.size,
        running = count(BackgroundTaskPhase.RUNNING),
        succeeded = count(BackgroundTaskPhase.SUCCEEDED),
        failed = count(BackgroundTaskPhase.FAILED),
        cancelled = count(BackgroundTaskPhase.CANCELLED),
        timedOut = count(BackgroundTaskPhase.TIMED_OUT),
        other = count(BackgroundTaskPhase.OTHER),
        focus = focus,
    )
}

/**
 * The agent's own status line at the end of the conversation.
 *
 * The operation text already names the running tool (via `operationLabel`), so when the
 * transcript itself shows a running tool summary the line would repeat it — then it stays
 * hidden. No text, no line.
 */
internal fun conversationStatusLine(operationText: String?, runningStepRows: Int): String? =
    operationText?.trim()?.takeIf { it.isNotEmpty() && runningStepRows <= 0 }

/**
 * Everything appended after the last conversation row, in reading order.
 *
 * Subagent work is not a field here: `ConversationTimeline` renders its [WorkSummaryRow] door
 * in this appended item, and a second line would describe one job twice. Workflows never make
 * that bottom row appear; they remain in timeline rows, the status bar and the session menu
 * (docs/conversation-unified-view-plan.md).
 */
internal data class ConversationTail(
    val statusLine: String? = null,
    val background: BackgroundSummary? = null,
    /** Cached snapshot, reconnect or a lost backend: the card must say it is the last sync. */
    val backgroundStale: Boolean = false,
    /** `LiveProofJobs` label, kept from the status band so the entry does not disappear. */
    val proofJobs: String? = null,
) {
    val rowCount: Int get() = listOfNotNull(statusLine, background, proofJobs).size
    val isEmpty: Boolean get() = rowCount == 0
}

internal const val ConversationStatusLineTag = "conversation-status-line"
internal const val ConversationBackgroundTag = "conversation-background"
internal const val ConversationProofJobsTag = "conversation-proof-jobs"

/** One muted line: the pulsing dot plus the agent's own current operation, nothing else. */
@Composable
internal fun ConversationStatusLine(text: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth()
            .testTag(ConversationStatusLineTag)
            .semantics(mergeDescendants = true) { contentDescription = text }
            .heightIn(min = 32.dp)
            .padding(horizontal = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        PulsingDot(scheme.primary, size = 6.dp)
        Text(
            text,
            modifier = Modifier.weight(1f),
            style = PiType.caption,
            color = scheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Background commands as one card at the end of the conversation: real running count while it
 * runs, real outcome once it settles, and the same `BackgroundCommandsDialog` as the one door
 * for details and the output tail.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConversationBackgroundCard(
    summary: BackgroundSummary,
    stale: Boolean,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val description = buildString {
        if (stale) append("上次同步，")
        append(summary.actionLabel)
        if (summary.detail.isNotBlank()) append("，").append(summary.detail)
        if (stale) append("，只读")
    }
    Row(
        modifier = modifier.fillMaxWidth()
            .testTag(ConversationBackgroundTag)
            .clip(Radii.card)
            .background(scheme.surfaceVariant.copy(alpha = Tints.Block))
            .clickable(
                role = Role.Button,
                onClickLabel = if (summary.isRunning) "查看后台命令" else "查看输出尾部",
                onClick = onOpen,
            )
            .semantics(mergeDescendants = true) { contentDescription = description }
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        when {
            summary.hasFailure -> StatusDot(scheme.error, size = 6.dp)
            summary.isRunning -> PulsingDot(scheme.primary)
            summary.succeeded == summary.total -> Icon(
                Icons.Filled.Check,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = scheme.primary,
            )
            else -> StatusDot(scheme.onSurfaceVariant, size = 6.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            if (stale) Text(
                "上次同步 · 只读",
                style = PiType.micro.copy(fontWeight = FontWeight.SemiBold),
                color = scheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(
                    summary.headline,
                    style = PiType.footnote.copy(fontWeight = FontWeight.SemiBold),
                    color = scheme.onSurface,
                )
                if (summary.isRunning) Text(
                    "输出持续更新",
                    style = PiType.micro,
                    color = scheme.primary,
                )
            }
            if (summary.detail.isNotBlank()) Text(
                summary.detail,
                style = PiType.monoMicro,
                color = if (summary.hasFailure) scheme.error else scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (summary.isRunning) "点按查看命令与输出" else "点按查看输出尾部",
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

/** One door to work that lives outside the transcript (subagents, proof jobs). */
@Composable
internal fun ConversationWorkRow(
    text: String,
    actionLabel: String,
    tag: String,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth()
            .testTag(tag)
            .clip(Radii.chip)
            .clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = "$actionLabel，$text" }
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        StatusDot(scheme.primary, size = 6.dp)
        Text(
            text,
            modifier = Modifier.weight(1f),
            style = PiType.caption,
            color = scheme.onSurfaceVariant,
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
}