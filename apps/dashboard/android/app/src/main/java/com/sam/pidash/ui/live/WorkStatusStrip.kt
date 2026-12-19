package com.sam.pidash.ui.live

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.sam.pidash.data.remote.LiveSubagentWorkflow
import com.sam.pidash.ui.common.PulsingDot
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Spacing

internal const val WorkStatusStripTag = "work-status-strip"
internal const val WorkStatusStripRunningTag = "work-status-strip-running"

/** The visible fragments and written state of the one-line work door above the composer. */
internal data class WorkStatusStripModel(
    val focusText: String,
    val restText: String = "",
    val description: String,
) {
    val primaryText: String get() = focusText + restText
}

/**
 * Project only current running work; attention/failed history stays in the read-only sheet.
 * Aggregate counts remain authoritative when an older snapshot omitted the matching item list.
 */
internal fun workStatusStrip(
    work: LiveSubagentWorkflow?,
    stale: Boolean,
    sessionRunning: Boolean = true,
): WorkStatusStripModel? {
    if (work == null || stale) return null
    val summary = liveWorkSummary(work)
    // An accepted queued launch is not proof that work survived an idle session.
    // Keep explicit running snapshots/results: background work may outlive the main turn.
    if (summary.running == 0 || (!sessionRunning && !work.hasRunningEvidence)) return null

    val focusedRunning = summary.runningItems.firstOrNull()
    val focusText = focusedRunning?.label ?: "${summary.running} 项进行中"
    val restText = if (focusedRunning == null) "" else buildString {
        if (summary.running > 1) append(" 等 ${summary.running} 项")
        focusedRunning.progress?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
    }
    return WorkStatusStripModel(
        focusText = focusText,
        restText = restText,
        description = listOf(
            "查看$WorkSummaryTitle",
            "${summary.running} 项运行中",
            focusText + restText,
        ).joinToString("，"),
    )
}

/** A quiet, single-line button that opens the existing read-only work summary. */
@Composable
internal fun WorkStatusStrip(
    model: WorkStatusStripModel,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val bodyColor = scheme.onSurfaceVariant
    val focusColor = scheme.onSurface
    val primary = buildAnnotatedString {
        withStyle(SpanStyle(color = focusColor, fontWeight = FontWeight.SemiBold)) {
            append(model.focusText)
        }
        withStyle(SpanStyle(color = bodyColor)) { append(model.restText) }
    }
    Row(
        modifier = modifier.fillMaxWidth()
            .testTag(WorkStatusStripTag)
            .clickable(onClickLabel = "查看$WorkSummaryTitle", role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = model.description }
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PulsingDot(scheme.primary, modifier = Modifier.testTag(WorkStatusStripRunningTag))
        Spacer(Modifier.width(Spacing.sm))
        Text(
            primary,
            modifier = Modifier.weight(1f),
            style = PiType.caption,
            color = bodyColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            softWrap = false,
        )
        Spacer(Modifier.width(Spacing.sm))
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = scheme.onSurfaceVariant,
        )
    }
}
