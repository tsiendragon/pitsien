package com.sam.pidash.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.ui.common.FailureGlyph
import com.sam.pidash.ui.common.MetaAction
import com.sam.pidash.ui.common.PulsingDot
import com.sam.pidash.ui.common.StatusDot
import com.sam.pidash.ui.common.SuccessGlyph
import com.sam.pidash.ui.theme.Hairline
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.ui.theme.Tints

/** Tag on the scrolling list, so tests can scroll it and read its offset. */
internal const val StepListTag = "step-list"

/**
 * The middle level of the tool drill-down: a bottom sheet listing the real steps of one turn.
 *
 * It carries only what the protocol actually has — `toolName`, a one-line argument preview and
 * the real `done / running / error / unknown` state. Per-call duration, exit codes, re-run and
 * sub-agent message bodies have no source in the Live protocol, so they are deliberately absent
 * instead of being invented (see docs/session-detail-mock-review-b.md §1).
 *
 * One row opens the existing [StepDetailDialog], which is the same surface the activity card
 * used before; closing that dialog returns to the list with its scroll position intact, and
 * dismissing the list closes the whole layer.
 *
 * The file/URL openers are the screen's own (the same callbacks the transcript uses), so a step
 * that names a file — `/…/mock/index.html` or `docs/report.html` — opens it in the existing
 * preview instead of being dead text. This surface adds no callbacks of its own: with neither
 * opener passed it simply shows no link buttons.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StepListSheet(
    steps: List<LiveTimelineItem>,
    onDismiss: () -> Unit,
    /** Compact sync is still loading the full record. */
    loading: Boolean = false,
    /** Last failure of "加载完整记录", shown verbatim; null while fine. */
    error: String? = null,
    onLoadFullDetail: () -> Unit = {},
    /** Opens a file a step names; null leaves the detail dialog without file buttons. */
    onOpenPath: ((String) -> Unit)? = null,
    /** Opens a `http(s)` link a step contains; null leaves it without link buttons. */
    onOpenUrl: ((String) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val listState = rememberLazyListState()
    val keys = remember(steps) { stepRowKeys(steps) }
    // Honest state: compact sync omits arguments/outputs, so most rows have no body to show yet.
    val omitted = remember(steps) {
        steps.any { it.toolArgsOmitted || it.toolOutputOmitted || it.imagesOmitted }
    }
    val failed = steps.count { it.isError || it.status == "error" }
    val running = steps.count { !it.isError && it.status != "error" && it.status == "running" }
    val unknown = steps.count { stepStatusLabel(it) == UNKNOWN_LABEL }
    val summary = buildList {
        add("${steps.size} 步")
        if (failed > 0) add("$failed 失败")
        if (running > 0) add("$running 进行中")
        if (unknown > 0) add("$unknown 状态未确认")
    }.joinToString(" · ")
    // The opened step is remembered by position, not by `id`: a merged tool call/result pair can
    // repeat an id in the projection, so resolving by id could open a different row than the one
    // tapped. Row keys keep their duplicate suffix for `LazyColumn`; the detail follows the row.
    var openStepIndex by remember { mutableStateOf<Int?>(null) }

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
                    Text("执行步骤", style = PiType.pageTitle)
                    Text(summary, style = PiType.caption, color = scheme.onSurfaceVariant)
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Close, "关闭步骤列表", Modifier.size(20.dp),
                        tint = scheme.onSurfaceVariant)
                }
            }

            if (omitted) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(scheme.surfaceVariant.copy(alpha = Tints.Block))
                        .padding(start = Spacing.lg, end = Spacing.sm, top = Spacing.xs, bottom = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                        Text(
                            "精简同步：命令参数与输出按需加载",
                            style = PiType.caption,
                            color = scheme.onSurfaceVariant,
                        )
                        if (loading) Text(
                            "正在加载完整记录…",
                            style = PiType.caption,
                            color = scheme.primary,
                        )
                    }
                    if (loading) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        // Same entry as the session chrome: one loader, never a second copy.
                        MetaAction(
                            text = if (error != null) "重试加载" else "加载完整记录",
                            onClick = onLoadFullDetail,
                            tint = scheme.primary,
                        )
                    }
                }
            }
            if (error != null) {
                Text(
                    error,
                    modifier = Modifier.fillMaxWidth()
                        .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
                    style = PiType.caption,
                    color = scheme.error,
                )
            }
            HorizontalDivider(color = scheme.outline.copy(alpha = Tints.Hairline))

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f).testTag(StepListTag),
                contentPadding = PaddingValues(bottom = Spacing.xl),
            ) {
                itemsIndexed(steps, key = { index, _ -> keys[index] }) { index, step ->
                    StepListRow(
                        index = index,
                        step = step,
                        onOpen = { openStepIndex = index },
                    )
                    if (index < steps.lastIndex) HorizontalDivider(
                        modifier = Modifier.padding(start = Spacing.lg),
                        thickness = Hairline,
                        color = scheme.outline.copy(alpha = Tints.Hairline),
                    )
                }
            }
        }
    }

    // Sibling window on purpose: the sheet stays composed (so the list keeps its scroll
    // position) while the one detail dialog sits above it. Out-of-range after a shorter
    // snapshot closes instead of opening whatever row now sits at that index.
    openStepIndex?.let { steps.getOrNull(it) }?.let { step ->
        StepDetailDialog(
            item = step,
            onDismiss = { openStepIndex = null },
            onOpenPath = onOpenPath,
            onOpenUrl = onOpenUrl,
        )
    }
}

/**
 * One step: index, tool name, one-line argument preview and its real status.
 *
 * The row is a single merged button for TalkBack ("第 3 步，bash，npm test，失败") instead of
 * four loose labels, and it is at least 48 dp tall at any font scale.
 */
@Composable
private fun StepListRow(index: Int, step: LiveTimelineItem, onOpen: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val name = step.toolName?.takeIf { it.isNotBlank() } ?: "工具"
    val preview = toolArgumentPreview(step)
    val status = stepStatusLabel(step)
    val description = listOfNotNull(
        "第 ${index + 1} 步",
        name,
        preview.takeIf { it.isNotBlank() },
        status,
    ).joinToString("，")
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClickLabel = "查看第 ${index + 1} 步详情", role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Text(
            "${index + 1}",
            style = PiType.caption,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.widthIn(min = 20.dp),
        )
        StepStatusGlyph(step)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(
                name,
                style = PiType.rowTitle,
                color = if (step.isError || step.status == "error") scheme.error else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (preview.isNotBlank()) Text(
                preview,
                style = PiType.monoMicro,
                color = scheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Status is written out, never implied by colour alone.
        Text(
            status,
            style = PiType.micro.copy(fontWeight = FontWeight.SemiBold),
            color = when {
                step.isError || step.status == "error" -> scheme.error
                step.status == "running" -> scheme.primary
                else -> scheme.onSurfaceVariant
            },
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

/**
 * The row's one state mark. A failure is the shared red cross — the same shape the conversation's
 * tool summary uses — and the row writes `失败` beside it, so neither list nor colour carries the
 * state alone. Running breathes, an unknown state stays a quiet dot, and only a settled step gets
 * the check.
 */
@Composable
private fun StepStatusGlyph(step: LiveTimelineItem) {
    val scheme = MaterialTheme.colorScheme
    when {
        step.isError || step.status == "error" -> FailureGlyph()
        step.status == "running" -> PulsingDot(scheme.primary)
        stepStatusLabel(step) == UNKNOWN_LABEL -> StatusDot(scheme.onSurfaceVariant, size = 6.dp)
        else -> SuccessGlyph()
    }
}

private const val UNKNOWN_LABEL = "状态未确认"

/**
 * Same wording as [StepDetailDialog] (`失败 / 进行中 / 状态未确认`), so one step never reads
 * differently in the list and in its detail.
 */
private fun stepStatusLabel(item: LiveTimelineItem): String = when {
    item.isError || item.status == "error" -> "失败"
    item.status == "running" -> "进行中"
    item.status != "done" -> UNKNOWN_LABEL
    else -> "完成"
}

/**
 * `LazyColumn` keys must be unique; a merged tool call/result pair can repeat an id in the
 * projection, so duplicates get a suffix instead of crashing the list.
 */
private fun stepRowKeys(steps: List<LiveTimelineItem>): List<String> {
    val seen = HashMap<String, Int>()
    return steps.map { step ->
        val base = step.id.ifBlank { "step" }
        val count = seen[base] ?: 0
        seen[base] = count + 1
        if (count == 0) base else "$base#$count"
    }
}