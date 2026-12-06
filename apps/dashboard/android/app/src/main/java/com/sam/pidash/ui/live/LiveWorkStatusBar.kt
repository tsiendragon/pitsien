package com.sam.pidash.ui.live

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.sam.pidash.data.remote.LiveProofJobs
import com.sam.pidash.data.remote.LiveScheduleSummary
import com.sam.pidash.data.remote.LiveSubagentWorkflow
import com.sam.pidash.data.remote.activeBackgroundTasks
import com.sam.pidash.domain.model.LiveBackgroundSnapshot
import com.sam.pidash.ui.common.PulsingDot
import com.sam.pidash.ui.common.StatusDot
import com.sam.pidash.ui.theme.PiType
import java.text.DateFormat
import java.util.Date

/**
 * What the session really published about ongoing work, plus whether it is current.
 *
 * A cached or reconnecting session keeps its real `subagentWorkflow` snapshot instead of having
 * it thrown away: dropping it is what made a long conversation look like nothing was ever
 * delegated. The snapshot is not evidence of work *now*, so every "is it running" answer is
 * gated on [isLive] and the UI marks the kept record as the last sync ([isStale]).
 */
internal data class LiveWorkState(
    val isLive: Boolean,
    val agentRunning: Boolean,
    val backgroundCount: Int?,
    val schedule: LiveScheduleSummary?,
    val needsInput: Boolean,
    val proofJobs: LiveProofJobs? = null,
    val subagentWorkflow: LiveSubagentWorkflow? = null,
) {
    /** Last known snapshot, already labelled: callers must not present it as current work. */
    val isStale: Boolean get() = !isLive
    val isExecuting: Boolean get() = isLive && (
        agentRunning || (backgroundCount ?: 0) > 0 ||
            (proofJobs?.running ?: 0) > 0 || (subagentWorkflow?.isExecuting ?: false)
        )
    val isWorking: Boolean get() = isExecuting || schedule != null || (proofJobs?.active ?: 0) > 0 ||
        (isLive && subagentWorkflow?.isWorking == true)
    val hasAttention: Boolean get() = isLive && subagentWorkflow?.hasAttention == true

    /** Live activity only; a kept snapshot is described by its own stale marker instead. */
    val subagentWorkflowLabel: String? get() = if (isLive) subagentWorkflow?.summaryLabel else null
    /** Shown only once the session has published proof jobs; settled-only lists stay quiet. */
    val proofJobsLabel: String? get() = proofJobs?.takeIf { it.jobs.isNotEmpty() }?.let { jobs ->
        val parts = buildList {
            if (jobs.running > 0) add("${jobs.running} 个运行中")
            if (jobs.queued > 0) add("${jobs.queued} 个排队")
            if (isEmpty()) add("无运行中")
        }
        "证明任务 ${parts.joinToString(" · ")} · 共 ${jobs.jobs.size} 个"
    }
    val scheduleHint: String get() = if (needsInput) "有待处理的请求" else "无需额外输入"
    val agentLabel: String get() = when {
        !isLive -> "工作状态待同步"
        agentRunning -> "主 Agent 工作中"
        else -> "主 Agent 空闲"
    }
    val backgroundLabel: String get() = when {
        !isLive -> "后台记录"
        backgroundCount == null -> "后台状态未知"
        backgroundCount == 0 -> "无后台命令运行"
        else -> "后台 $backgroundCount 个运行中"
    }
}

internal fun liveWorkState(
    agentStatus: String?,
    live: Boolean,
    background: LiveBackgroundSnapshot?,
    schedule: LiveScheduleSummary? = null,
    needsInput: Boolean = false,
    proofJobs: LiveProofJobs? = null,
    subagentWorkflow: LiveSubagentWorkflow? = null,
): LiveWorkState {
    val fresh = live && (agentStatus == "running" || agentStatus == "idle")
    return LiveWorkState(
        isLive = fresh,
        agentRunning = fresh && agentStatus == "running",
        backgroundCount = background?.takeIf { fresh }?.activeBackgroundTasks()?.size,
        schedule = schedule?.takeIf { fresh },
        needsInput = needsInput && fresh,
        proofJobs = proofJobs?.takeIf { fresh },
        // Kept on purpose: a session that is briefly cached or reconnecting still has real
        // subagent/workflow records, and the reader must find them instead of an empty tail.
        // Nothing here claims they are current — see [LiveWorkState.isStale].
        subagentWorkflow = subagentWorkflow,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LiveWorkStatusBar(
    state: LiveWorkState,
    canOpenBackground: Boolean,
    onOpenBackground: () -> Unit,
    onOpenProofJobs: () -> Unit = {},
    onOpenSubagentWorkflow: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.isExecuting) PulsingDot(colors.primary, size = 6.dp)
            else StatusDot(
                when {
                    state.hasAttention -> colors.error
                    state.isWorking -> colors.primary
                    else -> colors.outline
                },
                size = 6.dp,
            )
            Text(state.agentLabel, Modifier.weight(1f), style = PiType.caption, color = colors.onSurfaceVariant)
            if (state.isLive || canOpenBackground) {
                val action = if (canOpenBackground) {
                    Modifier.clickable(role = Role.Button, onClickLabel = "查看后台命令", onClick = onOpenBackground)
                } else Modifier
                Text(
                    state.backgroundLabel,
                    modifier = action.padding(horizontal = 8.dp, vertical = 8.dp),
                    style = PiType.caption,
                    color = if (canOpenBackground) colors.primary else colors.onSurfaceVariant,
                )
            }
        }
        // Only a live snapshot may be described as running here. A cached/reconnecting session
        // keeps its real records (see [LiveWorkState.subagentWorkflow]) but they are described by
        // the conversation's stale-marked work row instead, so the same job is never shown twice
        // and never as work that is happening now.
        if (state.isLive) state.subagentWorkflow?.summaryParts?.takeIf { it.isNotEmpty() }?.let { parts ->
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "查看子 Agent 和工作流",
                        onClick = onOpenSubagentWorkflow,
                    )
                    .padding(start = 14.dp, end = 8.dp, top = 2.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                parts.forEach { part ->
                    Text(
                        part.text,
                        style = PiType.caption,
                        color = if (part.attention) colors.error else colors.primary,
                        maxLines = 1,
                    )
                }
            }
        }
        state.schedule?.let { schedule ->
            val next = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(schedule.nextRunAt))
            Text(
                "${schedule.count} 个定时任务等候触发 · 下次 $next · ${state.scheduleHint}",
                modifier = Modifier.padding(start = 14.dp, end = 8.dp, bottom = 8.dp),
                style = PiType.caption,
                color = colors.onSurfaceVariant,
            )
        }
        state.proofJobsLabel?.let { label ->
            Text(
                label,
                modifier = Modifier
                    .clickable(role = Role.Button, onClickLabel = "查看证明任务", onClick = onOpenProofJobs)
                    .padding(start = 14.dp, end = 8.dp, top = 2.dp, bottom = 8.dp),
                style = PiType.caption,
                color = colors.primary,
            )
        }
    }
}
