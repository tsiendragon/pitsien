package com.sam.pidash.ui.live

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sam.pidash.domain.model.GoalSummary
import com.sam.pidash.domain.model.goalChipDescription
import com.sam.pidash.domain.model.goalChipLabel
import com.sam.pidash.ui.common.StatusDot
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing

/**
 * The compact goal entry in the session title: state word plus (when there is room) the
 * warning. It is a door to [LiveGoalDialog], not a second goal view — it never shows the
 * objective and never carries a progress bar, so the title area stays one line.
 *
 * The state never relies on colour: the status word is always written, and a pending
 * blocker or a stale anchor adds the "待处理" words and a warning glyph. No animation here;
 * a static [StatusDot] is enough and does not compete with the running-session breath.
 */
@Composable
internal fun GoalStatusChip(
    summary: GoalSummary,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val description = remember(summary) { goalChipDescription(summary) }
    Row(
        modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clip(Radii.chip)
            .clickable(onClickLabel = "打开目标详情", role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        StatusDot(goalStatusColor(summary, scheme.primary, scheme.tertiary, scheme.onSurfaceVariant), size = 6.dp)
        Text(
            goalChipLabel(summary, withPending = !compact),
            style = PiType.caption,
            color = if (summary.needsAttention) scheme.error else scheme.onSurfaceVariant,
            maxLines = 1,
        )
        // Narrow screens and huge font scales drop the extra words but keep the warning
        // glyph, so "needs you" is still visible without widening the header.
        if (compact && summary.needsAttention) {
            Icon(
                Icons.Filled.Warning,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = scheme.error,
            )
        }
    }
}

/** Active is the accent, a finished goal the tertiary (done) colour, everything else muted. */
private fun goalStatusColor(
    summary: GoalSummary,
    accent: Color,
    done: Color,
    muted: Color,
): Color = when (summary.status) {
    "active" -> accent
    "complete" -> done
    else -> muted
}

/**
 * The session title's second line: the goal door when the session has a goal, then the
 * project and model facts. Without a goal nothing is reserved, so the old line is unchanged.
 */
@Composable
internal fun SessionSubtitleRow(
    goal: GoalSummary?,
    subtitle: String,
    compactGoal: Boolean,
    onOpenGoal: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        // Measured before the facts, so a long path or model id truncates first and the
        // goal state stays readable.
        goal?.let { GoalStatusChip(it, onOpen = onOpenGoal, compact = compactGoal) }
        Text(
            subtitle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = PiType.caption,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}