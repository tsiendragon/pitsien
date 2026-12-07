package com.sam.pidash.ui.live

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sam.pidash.data.remote.LiveWorkflowLaunch
import com.sam.pidash.data.remote.LiveWorkflowRecord
import com.sam.pidash.data.remote.LiveWorkflowStage
import com.sam.pidash.data.remote.LiveWorkflowTask
import com.sam.pidash.data.remote.liveWorkStatusLabel
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.ui.theme.Tints

internal const val WorkflowDetailSheetTag = "workflow-detail-sheet"

/** Focused read-only detail for one exactly associated workflow launch. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkflowDetailSheet(
    workflow: LiveWorkflowRecord,
    launch: LiveWorkflowLaunch,
    stale: Boolean,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = Radii.sheet,
        containerColor = scheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            Row(
                Modifier.fillMaxWidth().padding(start = Spacing.lg, end = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(vertical = Spacing.xs)) {
                    Text("工作流详情", style = PiType.pageTitle)
                    Text(workflow.label, style = PiType.rowTitle)
                    Text(
                        workflowTimelineStatus(workflow, stale),
                        style = PiType.caption,
                        color = if (workflow.hasFailed && !stale) scheme.error else scheme.onSurfaceVariant,
                    )
                    workflow.progressLabel?.let {
                        Text(it, style = PiType.caption, color = scheme.onSurfaceVariant)
                    }
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Close, "关闭工作流详情", Modifier.size(20.dp))
                }
            }
            if (stale) Text(
                "上次同步 · 只读：状态可能已经变化；重新连接后自动更新。",
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.xs),
                style = PiType.caption.copy(fontWeight = FontWeight.SemiBold),
                color = scheme.onSurfaceVariant,
            )
            HorizontalDivider(color = scheme.outline.copy(alpha = Tints.Hairline))
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f).testTag(WorkflowDetailSheetTag),
            ) {
                item(key = "identity") {
                    Text(
                        listOfNotNull(
                            "工作流 ${workflow.id}",
                            launch.workId?.let { "工作 $it" },
                            "调用 ${launch.toolCallId}",
                        ).joinToString("\n"),
                        modifier = Modifier.fillMaxWidth().padding(Spacing.lg),
                        style = PiType.monoMicro,
                        color = scheme.onSurfaceVariant,
                    )
                }
                if (workflow.stages.isEmpty()) {
                    item(key = "stages-empty") {
                        Text(
                            "接口未提供阶段或任务明细。",
                            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                            style = PiType.caption,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                } else {
                    items(workflow.stages, key = { "stage:${it.id}" }) { stage ->
                        WorkflowStageDetail(stage)
                    }
                }
                item(key = "read-only") {
                    Text(
                        "只读：启动、重试、暂停和审批仍在 Pi Workbench 中操作。",
                        modifier = Modifier.padding(Spacing.lg),
                        style = PiType.caption,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkflowStageDetail(stage: LiveWorkflowStage) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.sm)) {
        Text(stage.label, style = PiType.action.copy(fontWeight = FontWeight.SemiBold))
        Text(
            liveWorkStatusLabel(stage.status),
            style = PiType.caption,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        stage.tasks.forEach { task -> WorkflowTaskDetail(task) }
    }
}

@Composable
private fun WorkflowTaskDetail(task: LiveWorkflowTask) {
    Column(Modifier.fillMaxWidth().padding(start = Spacing.md, top = Spacing.xs)) {
        Text(task.label, style = PiType.subhead)
        Text(
            liveWorkStatusLabel(task.status),
            style = PiType.caption,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        listOfNotNull(
            task.sessionId?.let { "会话 $it" },
            task.runId?.let { "运行 $it" },
        ).joinToString(" · ").takeIf { it.isNotBlank() }?.let {
            Text(it, style = PiType.monoMicro, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        task.error?.let {
            Text("错误：$it", style = PiType.caption, color = MaterialTheme.colorScheme.error)
        }
    }
}
